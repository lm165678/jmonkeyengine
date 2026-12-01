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
package com.jme3.renderer.rgi;

import java.util.regex.Pattern;

/**
 * Backend source adaptation for explicitly created RGI programs. Imported legacy
 * Material programs retain their original source. This is not a GLSL parser or
 * an automatic conversion of arbitrary legacy uniforms into Vulkan descriptors.
 * Common source bodies omit #version, use explicit attribute/varying locations,
 * RGI_SAMPLER(set,binding), and RGI_INSTANCE_INDEX. They retain OpenGL clip depth;
 * Vulkan applies the depth conversion once in its generated vertex entry point.
 * The same bodies can be passed in RGIShaderProgram.Stage with language GLSL430.
 *
 * <pre>{@code
 * // 第一步：通过公共宏编写一份 GLSL；普通 Material 仍使用 J3MD。
 * String body = "layout(location=0) in vec2 inPosition;\n"
 *         + "void main() { gl_Position = vec4(inPosition, 0, 1); }";
 * // 第二步：在渲染线程创建着色器；后端自动生成所需的源码版本及坐标适配。
 * RGIShaderProgram program = rgi.RGICreateShaderProgram(
 *         new RGIShaderProgram.Descriptor(new RGIShaderProgram.Stage(
 *                 com.jme3.shader.Shader.ShaderType.Vertex, "GLSL430", body, ""), fragmentStage));
 * // 第三步：将 program 放入 GraphicsPipeline，并与 ShaderBindings 配合使用。
 * // 完整资源和生命周期示例见 TestRGIResources。
 * }</pre>
 */
public final class RGIGlslSource {
    private static final Pattern VERSION = Pattern.compile("(?m)^\\s*#\\s*version\\b");

    private RGIGlslSource() {
    }

    /** Returns a versionless body for the normal OpenGL shader-source uploader. */
    public static String RGIForOpenGLBody(String source, boolean vertex) {
        return prepare(source, false, vertex);
    }

    /** Returns complete Vulkan GLSL 450; entry point main maps OpenGL clip depth. */
    public static String RGIForVulkan(String source, boolean vertex) {
        return "#version 450\n" + prepare(source, true, vertex);
    }

    private static String prepare(String source, boolean vulkan, boolean vertex) {
        if (source == null || source.trim().isEmpty() || VERSION.matcher(source).find()) {
            throw new IllegalArgumentException("Common GLSL must be a nonempty body without #version");
        }
        StringBuilder result = new StringBuilder(source.length() + 512);
        result.append(vulkan
                ? "#define RGI_SAMPLER(s,b) layout(set=s,binding=b)\n"
                : "#define RGI_SAMPLER(s,b) layout(binding=b)\n");
        if (vertex) {
            result.append(vulkan
                    ? "#define RGI_INSTANCE_INDEX gl_InstanceIndex\n#define main RGI_SourceMain\n"
                    : "uniform int m_RGI_FirstInstance;\n#define RGI_INSTANCE_INDEX (gl_InstanceID + m_RGI_FirstInstance)\n");
        }
        result.append("#line 1\n").append(source).append('\n');
        if (vulkan && vertex) {
            result.append("#undef main\nvoid main() {\n    RGI_SourceMain();\n")
                    .append("    gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5;\n}\n");
        }
        return result.toString();
    }
}
