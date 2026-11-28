package com.jme3.renderer.lwjgl;

import com.jme3.app.LegacyApplication;
import com.jme3.asset.AssetManager;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.jme3.shader.plugins.ShaderAssetKey;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.opengl.GL43.*;

/**
 * Opt-in native regression for the actual probe parallax GLSL. Run with
 * {@code -Djme.nativeShaderTests=true} on an OpenGL 4.3 desktop, or invoke main
 * with the engine runtime classpath. The hidden context never opens an SDK.
 * The IBL lookup returns its direction so angular errors remain observable
 * without depending on a particular HDR environment or prefilter resolution.
 * Both material-toggle variants are checked. Invoke main with {@code --legacy}
 * to emit disabled-variant float bits for comparison with pre-change resources.
 * The complete PBR ShaderNode fragment also compiles as GLSL150 without an outer
 * GLSLCompat import, matching the generated asset-thumbnail shader contract.
 */
@EnabledIfSystemProperty(named = "jme.nativeShaderTests", matches = "true")
public class ProbeParallaxShaderTest {
    private static final float TOLERANCE = 0.00003f;

    @Test
    public void probeSamplingIsInvariantToSceneScaleAndTranslation() throws Exception {
        runNativeChecks(false);
    }

    public static void main(String[] arguments) throws Exception {
        runNativeChecks(arguments.length == 1 && "--legacy".equals(arguments[0]));
        System.out.println("PROBE_PARALLAX_SHADER_PASS");
    }

    private static void runNativeChecks(boolean legacyOnly) throws Exception {
        CompletableFuture<Void> result = new CompletableFuture<>();
        LegacyApplication application = new LegacyApplication() {
            @Override
            public void initialize() {
                super.initialize();
                try {
                    verifyStandalonePbrNode(getAssetManager());
                    for (boolean horizonFade : new boolean[]{false, true}) {
                        verify(horizonFade, false);
                        if (!legacyOnly) {
                            verify(horizonFade, true);
                        }
                    }
                    result.complete(null);
                } catch (Throwable failure) {
                    result.completeExceptionally(failure);
                } finally {
                    stop();
                }
            }

            @Override
            public void handleError(String message, Throwable failure) {
                result.completeExceptionally(new AssertionError(message, failure));
                stop();
            }
        };
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setUseInput(false);
        settings.setResolution(16, 16);
        application.setSettings(settings);
        try {
            application.start(JmeContext.Type.OffscreenSurface);
            result.get(60, TimeUnit.SECONDS);
        } finally {
            application.stop(true);
        }
    }

    private static void verifyStandalonePbrNode(AssetManager assets) {
        String node = (String) assets.loadAsset(new ShaderAssetKey(
                "Common/MatDefs/ShaderNodes/PBRLighting/pbrLighting.frag", true));
        String inputs = "uniform vec3 worldNormal;\nuniform vec3 viewDir;\n"
                + "uniform vec3 worldPosition;\nuniform vec4 lightColor;\n"
                + "uniform vec4 lightPosition;\nuniform mat4 viewMatrixInverse;\n"
                + "uniform vec4 lightDirection;\nuniform float metallic;\n"
                + "uniform float roughness;\nuniform vec4 baseColor;\n"
                + "uniform vec4 ambientLightColor;\nuniform float ao;\n"
                + "out vec4 outColor;\n";
        node = node.replace("void main(){", inputs + "void main(){");
        // These sampler aliases are emitted by Glsl150ShaderGenerator. In
        // particular, it does not provide the GLSLCompat-only mat3_sub alias.
        String header = "#version 150\n#define texture2D texture\n"
                + "#define textureCubeLod textureLod\n";
        for (boolean corrections : new boolean[]{false, true}) {
            int vertex = glCreateShader(GL_VERTEX_SHADER);
            int fragment = glCreateShader(GL_FRAGMENT_SHADER);
            int program = glCreateProgram();
            try {
                glShaderSource(vertex, "#version 150\nvoid main() { gl_Position = vec4(0.0); }\n");
                glCompileShader(vertex);
                assertEquals(GL_TRUE, glGetShaderi(vertex, GL_COMPILE_STATUS), glGetShaderInfoLog(vertex));
                glShaderSource(fragment, header + (corrections
                        ? "#define GI_SPECULAR_OCCLUSION\n" : "") + node);
                glCompileShader(fragment);
                assertEquals(GL_TRUE, glGetShaderi(fragment, GL_COMPILE_STATUS),
                        "Standalone PBR ShaderNode GLSL150: " + glGetShaderInfoLog(fragment));
                glAttachShader(program, vertex);
                glAttachShader(program, fragment);
                glLinkProgram(program);
                assertEquals(GL_TRUE, glGetProgrami(program, GL_LINK_STATUS), glGetProgramInfoLog(program));
            } finally {
                glDeleteProgram(program);
                glDeleteShader(fragment);
                glDeleteShader(vertex);
            }
        }
        System.out.println("PBR_NODE_STANDALONE_GLSL150_PASS");
    }

    private static void verify(boolean horizonFade, boolean corrections) throws IOException {
        String library;
        try (InputStream input = ProbeParallaxShaderTest.class.getResourceAsStream(
                "/Common/ShaderLib/PBR.glsllib")) {
            if (input == null) {
                throw new IOException("PBR shader resource is missing");
            }
            library = new String(input.readAllBytes(), StandardCharsets.US_ASCII);
        }
        String source = "#version 430 core\n#define NB_PROBES 1\n"
                + (horizonFade ? "#define HORIZON_FADE\n" : "")
                + (corrections ? "#define GI_SPECULAR_OCCLUSION\n" : "")
                + "const float PBR_EPSILON = 1e-6;\n"
                + "mat3 mat3_sub(mat4 value) { return mat3(value); }\n"
                + "vec3 sphericalHarmonics(vec3 n, vec3 sh[9]) { return vec3(0.0); }\n"
                + "float computeSpecularAO(float ao, float r, float v) { return 1.0; }\n"
                + "vec3 ApproximateSpecularIBLPolynomial(samplerCube map, vec3 f0, float r, "
                + "float v, vec3 ray, float mips) { return normalize(ray); }\n"
                + function(library, "pbrNonZero")
                + function(library, "pbrSafeReciprocal")
                + function(library, "getSpecularDominantDir")
                + function(library, "renderProbe")
                + "layout(local_size_x=1) in;\n"
                + "layout(std430, binding=0) buffer Result { vec4 result; };\n"
                + "uniform vec3 position;\nuniform mat4 probe;\n"
                + "uniform samplerCube unusedMap;\n"
                + "void main() {\n"
                + "    vec3 coefficients[9];\n"
                + "    for (int index=0; index<9; index++) { coefficients[index]=vec3(0.0); }\n"
                + "    vec3 color;\n"
                + "    float coverage = renderProbe(normalize(vec3(0.8,0.4,0.4)), position, "
                + "vec3(0.0,1.0,0.0), vec3(1.0,0.0,0.0), 0.6, vec4(0.0), vec4(1.0), "
                + "0.5, vec3(1.0), probe, coefficients, unusedMap, color);\n"
                + "    result = vec4(color, coverage);\n}\n";
        int shader = glCreateShader(GL_COMPUTE_SHADER);
        int program = glCreateProgram();
        int buffer = glGenBuffers();
        try {
            glShaderSource(shader, source);
            glCompileShader(shader);
            assertEquals(GL_TRUE, glGetShaderi(shader, GL_COMPILE_STATUS), glGetShaderInfoLog(shader));
            glAttachShader(program, shader);
            glLinkProgram(program);
            assertEquals(GL_TRUE, glGetProgrami(program, GL_LINK_STATUS), glGetProgramInfoLog(program));
            glUseProgram(program);
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, buffer);
            glBufferData(GL_SHADER_STORAGE_BUFFER, 16, GL_DYNAMIC_READ);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, buffer);

            Vector3f position = new Vector3f(0.2f, 0.3f, 0.1f);
            Vector3f extents = new Vector3f(2f, 1f, 3f);
            float[] baseline = sample(program, box(Vector3f.ZERO, extents, Quaternion.IDENTITY), position);
            if (!corrections) {
                recordLegacy(horizonFade, "baseline", baseline);
            }
            for (float scale : new float[]{0.1f, 10f, 100f}) {
                float[] scaled = sample(program,
                        box(Vector3f.ZERO, extents.mult(scale), Quaternion.IDENTITY), position.mult(scale));
                if (corrections) {
                    assertSampleEquals("world scale " + scale + ", horizon=" + horizonFade, baseline, scaled);
                } else {
                    recordLegacy(horizonFade, "scale=" + scale, scaled);
                    if (!horizonFade && scale == 0.1f) {
                        assertEquals(-0.25713354f, scaled[0], TOLERANCE, "legacy angular response");
                    }
                }
            }

            Vector3f translation = new Vector3f(5f, 1f, -3f);
            float[] translated = sample(program, box(translation, extents, Quaternion.IDENTITY),
                    position.add(translation));
            assertSampleEquals("world translation, horizon=" + horizonFade, baseline, translated);
            if (!corrections) {
                recordLegacy(horizonFade, "translated", translated);
            }

            Quaternion rotation = new Quaternion().fromAngleAxis(1.1f, Vector3f.UNIT_Y);
            Vector3f localPosition = new Vector3f(1.2f, 0.2f, 0.3f);
            float[] rotated = sample(program, box(translation, extents, rotation),
                    rotation.mult(localPosition).addLocal(translation));
            assertEquals(corrections ? 0.6f : 2.1317496f, rotated[3], TOLERANCE,
                    "translated, rotated OBB distance field");
            if (!corrections) {
                recordLegacy(horizonFade, "rotated", rotated);
            }
        } finally {
            glUseProgram(0);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, 0);
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, 0);
            glDeleteBuffers(buffer);
            glDeleteProgram(program);
            glDeleteShader(shader);
        }
    }

    private static float[] sample(int program, float[] probe, Vector3f position) {
        glUniformMatrix4fv(glGetUniformLocation(program, "probe"), false, probe);
        glUniform3f(glGetUniformLocation(program, "position"), position.x, position.y, position.z);
        glDispatchCompute(1, 1, 1);
        glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT | GL_SHADER_STORAGE_BARRIER_BIT);
        float[] output = new float[4];
        glGetBufferSubData(GL_SHADER_STORAGE_BUFFER, 0, output);
        for (float value : output) {
            assertTrue(Float.isFinite(value), "probe output must remain finite");
        }
        return output;
    }

    private static float[] box(Vector3f center, Vector3f extents, Quaternion rotation) {
        Matrix3f axes = rotation.toRotationMatrix();
        return new float[]{
            axes.get(0, 0), axes.get(1, 0), axes.get(2, 0), extents.x,
            axes.get(0, 1), axes.get(1, 1), axes.get(2, 1), extents.y,
            axes.get(0, 2), axes.get(1, 2), axes.get(2, 2), extents.z,
            center.x, center.y, center.z, 6.125f
        };
    }

    private static void assertSampleEquals(String message, float[] expected, float[] actual) {
        for (int channel = 0; channel < 4; channel++) {
            assertEquals(expected[channel], actual[channel], TOLERANCE, message + ", channel " + channel);
        }
    }

    private static void recordLegacy(boolean horizonFade, String name, float[] sample) {
        StringBuilder bits = new StringBuilder("PROBE_PARALLAX_LEGACY_BITS horizon=");
        bits.append(horizonFade).append(' ').append(name);
        for (float value : sample) {
            bits.append(' ').append(Integer.toHexString(Float.floatToRawIntBits(value)));
        }
        System.out.println(bits);
    }

    private static String function(String library, String name) {
        int nameStart = library.indexOf(name + "(");
        if (nameStart < 0) {
            throw new AssertionError("Missing GLSL function " + name);
        }
        int start = library.lastIndexOf('\n', nameStart) + 1;
        int open = library.indexOf('{', nameStart);
        int depth = 1;
        int end = open + 1;
        while (depth > 0 && end < library.length()) {
            char character = library.charAt(end++);
            if (character == '{') {
                depth++;
            } else if (character == '}') {
                depth--;
            }
        }
        return library.substring(start, end) + '\n';
    }
}
