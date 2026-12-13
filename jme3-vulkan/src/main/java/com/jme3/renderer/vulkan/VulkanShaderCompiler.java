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
package com.jme3.renderer.vulkan;

import com.jme3.renderer.RendererException;
import com.jme3.shader.Shader.ShaderType;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import static org.lwjgl.util.shaderc.Shaderc.*;

/** Pipeline-creation compiler; result storage never escapes the module-creation scope. */
final class VulkanShaderCompiler {
    private VulkanShaderCompiler() {
    }

    static Compilation compile(String source, boolean vertex) {
        return compile(source, vertex ? shaderc_vertex_shader : shaderc_fragment_shader, false);
    }

    static Compilation compileCompute(String source) {
        return compile(source, shaderc_compute_shader, false);
    }

    static Compilation compile(String source, ShaderType stage) {
        return compile(source, kind(stage), false);
    }

    static String preprocess(String source, ShaderType stage) {
        return preprocess(source, kind(stage));
    }

    private static int kind(ShaderType stage) {
        switch (stage) {
            case Vertex:
                return shaderc_vertex_shader;
            case Fragment:
                return shaderc_fragment_shader;
            case Geometry:
                return shaderc_geometry_shader;
            case TessellationControl:
                return shaderc_tess_control_shader;
            case TessellationEvaluation:
                return shaderc_tess_evaluation_shader;
            case Compute:
                return shaderc_compute_shader;
            default:
                throw new UnsupportedOperationException("Unsupported Vulkan shader stage " + stage);
        }
    }

    static String preprocess(String source, boolean vertex) {
        return preprocess(source, vertex ? shaderc_vertex_shader : shaderc_fragment_shader);
    }

    static String preprocessCompute(String source) {
        return preprocess(source, shaderc_compute_shader);
    }

    private static String preprocess(String source, int kind) {
        try (Compilation result = compile(source, kind, true)) {
            ByteBuffer text = result.code();
            byte[] bytes = new byte[text.remaining()];
            text.get(bytes);
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static Compilation compile(String source, int kind, boolean preprocess) {
        long compiler = shaderc_compiler_initialize();
        if (compiler == 0) {
            throw new RendererException("Unable to initialize shaderc");
        }
        long options = 0;
        long result = 0;
        ByteBuffer sourceBytes = null;
        try {
            options = shaderc_compile_options_initialize();
            if (options == 0) {
                throw new RendererException("Unable to initialize shaderc options");
            }
            shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_0);
            shaderc_compile_options_set_target_spirv(options, shaderc_spirv_version_1_0);
            // Keep unsupported push constants visible to reflection, even when unused.
            if (!preprocess && !source.contains("push_constant")) {
                shaderc_compile_options_set_optimization_level(options, shaderc_optimization_level_performance);
                // Reflection needs OpName and explicit bindings across all stages.
                shaderc_compile_options_set_generate_debug_info(options);
                shaderc_compile_options_set_preserve_bindings(options, true);
            }
            String name = kind == shaderc_compute_shader ? "RGI.comp" : kind == shaderc_vertex_shader ? "RGI.vert"
                    : kind == shaderc_geometry_shader ? "RGI.geom"
                    : kind == shaderc_tess_control_shader ? "RGI.tesc"
                    : kind == shaderc_tess_evaluation_shader ? "RGI.tese" : "RGI.frag";
            // Expanded material imports can exceed LWJGL's small temporary
            // stack. Keep source storage off-stack for both compiler entry points.
            sourceBytes = MemoryUtil.memUTF8(source, false);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer fileName = stack.UTF8(name);
                ByteBuffer entryPoint = stack.UTF8("main");
                result = preprocess ? shaderc_compile_into_preprocessed_text(compiler, sourceBytes, kind, fileName, entryPoint, options)
                        : shaderc_compile_into_spv(compiler, sourceBytes, kind, fileName, entryPoint, options);
            }
            if (result == 0) {
                throw new RendererException("shaderc returned no compilation result");
            }
            if (shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success) {
                throw new RendererException("RGI GLSL compilation failed: " + shaderc_result_get_error_message(result));
            }
            Compilation compiled = new Compilation(result);
            result = 0;
            return compiled;
        } finally {
            MemoryUtil.memFree(sourceBytes);
            if (result != 0) {
                shaderc_result_release(result);
            }
            if (options != 0) {
                shaderc_compile_options_release(options);
            }
            shaderc_compiler_release(compiler);
        }
    }

    static final class Compilation implements AutoCloseable {
        private long result;

        Compilation(long result) {
            this.result = result;
        }

        ByteBuffer code() {
            if (result == 0) {
                throw new IllegalStateException("Compiled shader was released");
            }
            return shaderc_result_get_bytes(result);
        }

        @Override
        public void close() {
            if (result != 0) {
                shaderc_result_release(result);
                result = 0;
            }
        }
    }

}
