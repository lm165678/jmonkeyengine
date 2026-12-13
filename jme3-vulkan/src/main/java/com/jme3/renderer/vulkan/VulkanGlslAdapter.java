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

import com.jme3.renderer.rgi.RGIGlslSource;
import com.jme3.renderer.rgi.RGIShaderProgram;
import com.jme3.shader.Shader.ShaderType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Adapts declarations and legacy builtin spellings after shaderc preprocessing,
 * retaining their operations. Layout assignment is shared by adjacent stages, so declaration
 * order cannot accidentally connect different varyings or texture bindings.
 */
final class VulkanGlslAdapter {
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z_][A-Za-z_0-9]*|[0-9]+|[^\\s]");
    private static final Pattern DIRECTIVES = Pattern.compile("(?m)^[ \\t]*#[^\\r\\n]*");
    private static final Pattern COMPAT_COLOR = Pattern.compile(
            "(?m)^\\s*#\\s*define\\s+gl_FragColor\\s+outFragColor\\b");

    static final class Program {
        final Map<ShaderType, String> sources = new LinkedHashMap<>();
        final VulkanParameterLayout parameters = new VulkanParameterLayout();
        final Map<String, Integer> vertexLocations = new LinkedHashMap<>();
        final Map<Integer, Integer> vertexDefaults = new LinkedHashMap<>();
        final Map<String, String> indexedSamplers = new LinkedHashMap<>();
        final Map<String, VulkanTextureTable.Kind> indexedTypes = new LinkedHashMap<>();
        int parameterBinding = -1;
        boolean usesDrawParameters;
        String broadcastColor;
    }

    private static final class Token {
        final String text;
        final int start;
        final int end;

        Token(String text, int start, int end) {
            this.text = text;
            this.start = start;
            this.end = end;
        }
    }

    private static final class Declaration {
        String kind;
        String type;
        String name;
        int count = 1;
        boolean array;
        int start;
        int end;
        int binding = -1;
        int location = -1;
        boolean block;

        int locations() {
            int columns = type.startsWith("mat") ? Integer.parseInt(type.substring(3, 4)) : 1;
            return Math.multiplyExact(columns, count);
        }
    }

    private static final class Stage {
        ShaderType type;
        String source;
        List<Token> tokens;
        final List<Declaration> declarations = new ArrayList<>();
    }

    private static final class Edit {
        final int start;
        final int end;
        final String value;

        Edit(int start, int end, String value) {
            this.start = start;
            this.end = end;
            this.value = value;
        }
    }

    private VulkanGlslAdapter() {
    }

    static Program prepare(RGIShaderProgram.Descriptor descriptor) {
        return prepare(descriptor, false);
    }

    static Program prepare(RGIShaderProgram.Descriptor descriptor, boolean nativeClipDepth) {
        return prepare(descriptor, nativeClipDepth, 0);
    }

    static Program prepare(RGIShaderProgram.Descriptor descriptor, boolean nativeClipDepth, int tableCapacity) {
        Program result = new Program();
        List<Stage> stages = new ArrayList<>();
        Set<ShaderType> present = new HashSet<>();
        for (RGIShaderProgram.Stage input : descriptor.RGIStages()) {
            if (!input.language.startsWith("GLSL")) {
                throw new UnsupportedOperationException("Vulkan material adaptation requires GLSL");
            }
            if (!present.add(input.type)) {
                throw new IllegalArgumentException("Duplicate shader stage");
            }
        }
        if (present.contains(ShaderType.Compute) ? present.size() != 1
                : !present.contains(ShaderType.Vertex) || !present.contains(ShaderType.Fragment)) {
            throw new IllegalArgumentException("Expected one compute stage or a graphics program with vertex and fragment");
        }
        boolean geometry = present.contains(ShaderType.Geometry);
        boolean tessellation = present.contains(ShaderType.TessellationEvaluation);
        if (tessellation != present.contains(ShaderType.TessellationControl)) {
            throw new IllegalArgumentException("Vulkan requires both tessellation control and evaluation stages");
        }
        for (RGIShaderProgram.Stage input : descriptor.RGIStages()) {
            Stage stage = new Stage();
            stage.type = input.type;
            boolean vertex = stage.type == ShaderType.Vertex;
            String body = "#define " + stage.type.name().toUpperCase(Locale.ROOT) + "_SHADER 1\n"
                    + input.defines + "\n" + input.source;
            // Only the final pre-raster stage produces clip coordinates. In
            // particular, control points may still be in object space.
            if (stage.type == ShaderType.TessellationEvaluation && !geometry && !nativeClipDepth) {
                body = "#define main RGI_SourceMain\n" + body + "\n#undef main\n"
                        + "void main() {\n    RGI_SourceMain();\n"
                        + "    gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5;\n}\n";
            }
            String source = RGIGlslSource.RGIForVulkan(body, vertex, nativeClipDepth || geometry || tessellation);
            stage.source = VulkanShaderCompiler.preprocess(source, stage.type);
            stage.source = legacySyntax(stage.source, stage.type);
            stage.tokens = tokens(stage.source);
            declarations(stage);
            if (stage.type == ShaderType.Fragment) {
                result.broadcastColor = legacyBroadcastColor(stage, body);
            }
            stages.add(stage);
        }
        stages.sort(Comparator.comparingInt(stage -> STAGE_ORDER.indexOf(stage.type)));
        List<Declaration> resources = new ArrayList<>();
        // A sampler shared across stages must have one representation. An
        // explicit layout in any stage takes precedence over indexing.
        Set<String> conventional = Set.of();
        if (tableCapacity > 0) {
            conventional = new HashSet<>();
            for (Stage stage : stages) {
                for (Declaration declaration : stage.declarations) {
                    if (declaration.name.startsWith(VulkanTextureTable.PREFIX)
                            || declaration.name.startsWith(VulkanTextureTable.ARRAY)) {
                        tableCapacity = 0;
                    }
                    if (isResource(declaration) && !indexedSampler(stage, declaration)) {
                        conventional.add(declaration.name);
                    }
                }
            }
        }
        // Each boundary owns a location namespace. Match only adjacent
        // stages, including when an intermediate shader changes varying types.
        List<Declaration> inputs = new ArrayList<>();
        for (Stage stage : stages) {
            List<Declaration> outputs = new ArrayList<>();
            for (Declaration declaration : stage.declarations) {
                if (VulkanParameterLayout.BLOCK_NAME.equals(declaration.name)) {
                    throw new IllegalArgumentException("Reserved generated uniform block name");
                }
                if (tableCapacity > 0 && indexedSampler(stage, declaration)
                        && !conventional.contains(declaration.name)) {
                    String index = VulkanTextureTable.PREFIX + declaration.name.substring(2);
                    result.indexedSamplers.put(declaration.name, index);
                    VulkanTextureTable.Kind type = VulkanTextureTable.Kind.forType(declaration.type);
                    VulkanTextureTable.Kind previous = result.indexedTypes.put(declaration.name, type);
                    if (previous != null && previous != type) {
                        throw new IllegalArgumentException("Inconsistent sampler types for " + declaration.name);
                    }
                    result.parameters.add(index, "int", 1, false);
                } else if (isNumeric(declaration)) {
                    result.parameters.add(declaration.name, declaration.type, declaration.count, declaration.array);
                } else if (isResource(declaration)) {
                    resources.add(declaration);
                } else if (!declaration.block && "in".equals(declaration.kind)) {
                    inputs.add(declaration);
                } else if (!declaration.block && "out".equals(declaration.kind)) {
                    outputs.add(declaration);
                }
            }
            assign(inputs, false);
            if (stage.type == ShaderType.Vertex) {
                for (Declaration attribute : inputs) {
                    result.vertexLocations.put(attribute.name, attribute.location);
                    int format = VulkanVertexLayout.defaultFormat(attribute.type);
                    for (int column = 0; column < attribute.locations(); column++) {
                        result.vertexDefaults.put(attribute.location + column, format);
                    }
                }
            }
            inputs = outputs;
        }
        assign(resources, true);
        assign(inputs, false);
        if (!result.parameters.members.isEmpty()) {
            Set<Integer> occupied = new HashSet<>();
            for (Declaration declaration : resources) {
                occupied.add(declaration.binding);
            }
            result.parameterBinding = firstFree(occupied, 1);
        }
        for (Stage stage : stages) {
            List<Edit> edits = new ArrayList<>();
            Set<Integer> removedDeclarations = new HashSet<>();
            EnumSet<VulkanTextureTable.Kind> indexed = EnumSet.noneOf(VulkanTextureTable.Kind.class);
            for (Declaration declaration : stage.declarations) {
                if (result.indexedSamplers.containsKey(declaration.name) && indexedSampler(stage, declaration)) {
                    VulkanTextureTable.Kind type = result.indexedTypes.get(declaration.name);
                    indexed.add(type);
                    edits.add(new Edit(declaration.start, declaration.end, "\n#define " + declaration.name
                            + " " + type.array + "[" + result.indexedSamplers.get(declaration.name) + "]\n"));
                } else if (isNumeric(declaration)) {
                    if (removedDeclarations.add(declaration.start)) {
                        edits.add(new Edit(declaration.start, declaration.end, "\n"));
                    }
                } else if (isResource(declaration)) {
                    if (!hasLayout(stage.source, declaration, "binding")) {
                        edits.add(new Edit(declaration.start, declaration.start,
                                "layout(set=0,binding=" + declaration.binding + ") "));
                    }
                } else if (!declaration.block && ("in".equals(declaration.kind) || "out".equals(declaration.kind))) {
                    if (!hasLayout(stage.source, declaration, "location")) {
                        edits.add(new Edit(declaration.start, declaration.start,
                                "layout(location=" + declaration.location + ") "));
                    }
                }
            }
            for (Token token : stage.tokens) {
                if (stage.type == ShaderType.Geometry && !nativeClipDepth && "EmitVertex".equals(token.text)) {
                    edits.add(new Edit(token.start, token.end, "RGI_EmitVertex"));
                } else if ("gl_VertexID".equals(token.text)) {
                    edits.add(new Edit(token.start, token.end, "gl_VertexIndex"));
                } else if ("gl_InstanceID".equals(token.text)) {
                    // GL excludes firstInstance; Vulkan includes it, also for
                    // GPU-written indirect draws. Keep application indexing intact.
                    edits.add(new Edit(token.start, token.end, "(gl_InstanceIndex - gl_BaseInstanceARB)"));
                    result.usesDrawParameters = true;
                } else if (stage.type == ShaderType.Fragment && "gl_PointCoord".equals(token.text)) {
                    // The positive-height viewport preserves GL readback rows;
                    // point coordinates still need GL's upper-left convention.
                    edits.add(new Edit(token.start, token.end, "vec2(gl_PointCoord.x, 1.0 - gl_PointCoord.y)"));
                }
            }
            edits.sort(Comparator.comparingInt((Edit edit) -> edit.start).thenComparingInt(edit -> edit.end).reversed());
            StringBuilder adapted = new StringBuilder(stage.source);
            for (Edit edit : edits) {
                adapted.replace(edit.start, edit.end, edit.value);
            }
            if (stage.type == ShaderType.Geometry && !nativeClipDepth) {
                int versionEnd = adapted.indexOf("\n", adapted.indexOf("#version"));
                adapted.insert(versionEnd + 1, "void RGI_EmitVertex();\n");
                adapted.append("\nvoid RGI_EmitVertex() {\n"
                        + "    vec4 rgiPosition = gl_Position;\n"
                        + "    gl_Position.z = (rgiPosition.z + rgiPosition.w) * 0.5;\n"
                        + "    EmitVertex();\n"
                        + "    gl_Position = rgiPosition;\n}\n");
            }
            if (stage.type == ShaderType.Vertex && result.usesDrawParameters) {
                int versionEnd = adapted.indexOf("\n", adapted.indexOf("#version"));
                adapted.insert(versionEnd + 1, "#extension GL_ARB_shader_draw_parameters : require\n");
            }
            if (result.parameterBinding >= 0) {
                List<Token> remaining = tokens(adapted.toString());
                int insertion = remaining.isEmpty() ? adapted.length() : remaining.get(0).start;
                for (VulkanTextureTable.Kind type : indexed) {
                    adapted.insert(insertion, "layout(set=1,binding=" + type.ordinal() + ") uniform "
                            + type.type + " " + type.array + "[" + tableCapacity + "];\n");
                }
                adapted.insert(insertion, result.parameters.declaration(result.parameterBinding));
            }
            result.sources.put(stage.type, adapted.toString());
        }
        return result;
    }

    private static final List<ShaderType> STAGE_ORDER = List.of(ShaderType.Vertex,
            ShaderType.TessellationControl, ShaderType.TessellationEvaluation,
            ShaderType.Geometry, ShaderType.Fragment, ShaderType.Compute);

    /**
     * Legacy desktop gl_FragColor supplies one color to every selected draw
     * buffer. GLSLCompat aliases that name to a single unlocated outFragColor.
     * Respect all explicit locations, custom outputs and per-target shaders.
     */
    private static String legacyBroadcastColor(Stage stage, String original) {
        String color = null;
        for (Declaration declaration : stage.declarations) {
            if (!"out".equals(declaration.kind)) {
                continue;
            }
            if (color != null || declaration.location >= 0 || declaration.array
                    || declaration.block || !"vec4".equals(declaration.type)) {
                return null;
            }
            color = declaration.name;
        }
        if ("rgiLegacyFragmentColor".equals(color)
                || ("outFragColor".equals(color) && COMPAT_COLOR.matcher(original).find())) {
            return color;
        }
        return null;
    }

    /** Compile a wrapper only for an imported program's first use with this MRT width. */
    static String broadcastFragment(String source, String color, int targetCount) {
        if (color == null || targetCount < 2) {
            return source;
        }
        // A helper preserves early returns and discard in the original main.
        String prefix = "RGI_Broadcast";
        while (source.contains(prefix)) {
            prefix += "_";
        }
        int versionEnd = source.indexOf('\n', source.indexOf("#version"));
        StringBuilder variant = new StringBuilder(source);
        variant.insert(versionEnd + 1, "#define main " + prefix + "Main\n");
        variant.append("\n#undef main\nlayout(location=1) out vec4 ").append(prefix)
                .append("Colors[").append(targetCount - 1).append("];\nvoid main() {\n    ")
                .append(prefix).append("Main();\n");
        for (int i = 0; i < targetCount - 1; i++) {
            variant.append("    ").append(prefix).append("Colors[").append(i)
                    .append("] = ").append(color).append(";\n");
        }
        return variant.append("}\n").toString();
    }

    private static String legacySyntax(String source, ShaderType stage) {
        List<Token> tokens = tokens(source);
        StringBuilder result = new StringBuilder(source);
        boolean fragmentColor = false;
        for (int i = tokens.size() - 1; i >= 0; i--) {
            Token token = tokens.get(i);
            String replacement = null;
            switch (token.text) {
                case "attribute":
                    replacement = "in";
                    break;
                case "varying":
                    replacement = stage == ShaderType.Vertex ? "out" : "in";
                    break;
                case "texture1D":
                case "texture2D":
                case "texture3D":
                case "textureCube":
                    replacement = "texture";
                    break;
                case "texture2DProj":
                    replacement = "textureProj";
                    break;
                case "texture2DLod":
                case "textureCubeLod":
                    replacement = "textureLod";
                    break;
                case "gl_FragDepthEXT":
                    replacement = "gl_FragDepth";
                    break;
                case "gl_FragColor":
                    fragmentColor = true;
                    replacement = "rgiLegacyFragmentColor";
                    break;
                case "rgiLegacyFragmentColor":
                    throw new IllegalArgumentException("Reserved legacy fragment output name");
                default:
                    break;
            }
            if (replacement != null) {
                result.replace(token.start, token.end, replacement);
            }
        }
        if (fragmentColor) {
            if (stage != ShaderType.Fragment) {
                throw new IllegalArgumentException("gl_FragColor is only valid in a fragment shader");
            }
            int declaration = tokens(result.toString()).get(0).start;
            result.insert(declaration, "out vec4 rgiLegacyFragmentColor;\n");
        }
        return result.toString();
    }

    // Keep globals, explicit layouts, compound declarations, arrays and other
    // sampler types on the conventional path, including dynamic shadow inputs.
    private static boolean indexedSampler(Stage stage, Declaration declaration) {
        return (stage.type == ShaderType.Fragment || stage.type == ShaderType.Vertex)
                && "uniform".equals(declaration.kind) && VulkanTextureTable.Kind.forType(declaration.type) != null
                && declaration.name.startsWith("m_") && !declaration.array && !declaration.block
                && stage.source.startsWith("uniform", declaration.start)
                && !stage.source.substring(declaration.start, declaration.end).contains(",");
    }

    private static boolean isNumeric(Declaration declaration) {
        return "uniform".equals(declaration.kind) && !declaration.block
                && !declaration.type.contains("sampler") && !declaration.type.contains("image");
    }

    private static boolean isResource(Declaration declaration) {
        return "buffer".equals(declaration.kind) || "uniform".equals(declaration.kind) && !isNumeric(declaration);
    }

    private static boolean hasLayout(String source, Declaration declaration, String name) {
        return Pattern.compile("\\b" + name + "\\s*=").matcher(source.substring(declaration.start, declaration.end)).find();
    }

    private static void assign(List<Declaration> declarations, boolean binding) {
        Map<String, Declaration> names = new LinkedHashMap<>();
        Set<Integer> used = new HashSet<>();
        for (Declaration declaration : declarations) {
            Declaration previous = names.putIfAbsent(declaration.name, declaration);
            if (previous != null && (!previous.type.equals(declaration.type) || previous.count != declaration.count
                    || previous.array != declaration.array || previous.block != declaration.block)) {
                throw new IllegalArgumentException("Conflicting shader interface: " + declaration.name);
            }
            int explicit = binding ? declaration.binding : declaration.location;
            if (explicit >= 0) {
                int width = binding ? 1 : declaration.locations();
                for (int i = 0; i < width; i++) {
                    used.add(Math.addExact(explicit, i));
                }
                if (previous != null) {
                    int old = binding ? previous.binding : previous.location;
                    if (old >= 0 && old != explicit) {
                        throw new IllegalArgumentException("Conflicting explicit shader location/binding: " + declaration.name);
                    }
                    if (binding) {
                        previous.binding = explicit;
                    } else {
                        previous.location = explicit;
                    }
                }
            }
        }
        for (Declaration declaration : declarations) {
            Declaration canonical = names.get(declaration.name);
            int assigned = binding ? canonical.binding : canonical.location;
            int width = binding ? 1 : canonical.locations();
            if (assigned < 0) {
                assigned = firstFree(used, width);
                for (int i = 0; i < width; i++) {
                    used.add(assigned + i);
                }
                if (binding) {
                    canonical.binding = assigned;
                } else {
                    canonical.location = assigned;
                }
            }
            if (binding) {
                declaration.binding = assigned;
            } else {
                declaration.location = assigned;
            }
        }
    }

    private static int firstFree(Set<Integer> occupied, int width) {
        for (int start = 0; start < Integer.MAX_VALUE - width; start++) {
            boolean free = true;
            for (int i = 0; i < width; i++) {
                if (occupied.contains(start + i)) {
                    free = false;
                    break;
                }
            }
            if (free) {
                return start;
            }
        }
        throw new IllegalArgumentException("Shader location/binding space exhausted");
    }

    private static List<Token> tokens(String source) {
        String lexical = DIRECTIVES.matcher(source).replaceAll(match -> " ".repeat(match.group().length()));
        List<Token> tokens = new ArrayList<>();
        Matcher matcher = TOKEN.matcher(lexical);
        while (matcher.find()) {
            tokens.add(new Token(matcher.group(), matcher.start(), matcher.end()));
        }
        return tokens;
    }

    private static void declarations(Stage stage) {
        int depth = 0;
        int parentheses = 0;
        int first = 0;
        for (int i = 0; i < stage.tokens.size(); i++) {
            String token = stage.tokens.get(i).text;
            if (depth == 0) {
                if ("(".equals(token)) {
                    parentheses++;
                } else if (")".equals(token)) {
                    parentheses--;
                }
                if (parentheses == 0 && (";".equals(token) || "{".equals(token))) {
                    declaration(stage, first, i, "{".equals(token));
                    first = i + 1;
                }
            }
            if ("{".equals(token)) {
                depth++;
            } else if ("}".equals(token)) {
                depth--;
                if (depth == 0) {
                    first = i + 1;
                }
            }
        }
    }

    private static void declaration(Stage stage, int first, int end, boolean block) {
        int parentheses = 0;
        int storage = -1;
        for (int i = first; i < end; i++) {
            String token = stage.tokens.get(i).text;
            if ("(".equals(token)) {
                parentheses++;
            } else if (")".equals(token)) {
                parentheses--;
            } else if (parentheses == 0 && ("uniform".equals(token) || "buffer".equals(token)
                    || "in".equals(token) || "out".equals(token))) {
                storage = i;
                break;
            }
        }
        if (storage < 0) {
            return;
        }
        Declaration result = new Declaration();
        result.kind = stage.tokens.get(storage).text;
        int cursor = storage + 1;
        while (cursor < end && ("highp".equals(stage.tokens.get(cursor).text)
                || "mediump".equals(stage.tokens.get(cursor).text) || "lowp".equals(stage.tokens.get(cursor).text)
                || "readonly".equals(stage.tokens.get(cursor).text) || "writeonly".equals(stage.tokens.get(cursor).text)
                || "coherent".equals(stage.tokens.get(cursor).text) || "volatile".equals(stage.tokens.get(cursor).text)
                || "restrict".equals(stage.tokens.get(cursor).text))) {
            cursor++;
        }
        if (cursor >= end) {
            return; // Execution-mode declarations such as layout(early_fragment_tests) in.
        }
        result.type = stage.tokens.get(cursor++).text;
        result.block = block;
        // GLSL permits both vec2 samples[4] and vec2[4] samples. Normalize
        // type-level arrays before moving the declaration into the uniform block.
        boolean typeArray = !block && cursor < end && "[".equals(stage.tokens.get(cursor).text);
        if (typeArray) {
            if (cursor + 2 >= end || !"]".equals(stage.tokens.get(cursor + 2).text)) {
                throw new UnsupportedOperationException("Expected a constant one-dimensional interface type array");
            }
            result.count = Integer.parseInt(stage.tokens.get(cursor + 1).text);
            if (result.count <= 0) {
                throw new IllegalArgumentException("Shader interface array size must be positive");
            }
            result.array = true;
            cursor += 3;
        }
        result.name = block ? result.type : cursor < end ? stage.tokens.get(cursor++).text : "";
        if (result.name.isEmpty() || result.name.startsWith("gl_")) {
            return;
        }
        result.start = stage.tokens.get(first).start;
        result.end = stage.tokens.get(end).end;
        List<Declaration> declared = new ArrayList<>();
        declared.add(result);
        Declaration current = result;
        boolean vertexArray = "in".equals(result.kind) && (stage.type == ShaderType.Geometry
                || stage.type == ShaderType.TessellationControl || stage.type == ShaderType.TessellationEvaluation)
                || "out".equals(result.kind) && stage.type == ShaderType.TessellationControl;
        for (int i = first; vertexArray && i < storage; i++) {
            if ("patch".equals(stage.tokens.get(i).text)) {
                vertexArray = false;
            }
        }
        while (!block && cursor < end) {
            if ("[".equals(stage.tokens.get(cursor).text)) {
                if (vertexArray) {
                    // The outer dimension selects a vertex, not a location.
                    int close = cursor + 1;
                    if (close < end && !"]".equals(stage.tokens.get(close).text)) {
                        Integer.parseInt(stage.tokens.get(close++).text);
                    }
                    if (close >= end || !"]".equals(stage.tokens.get(close).text)) {
                        throw new UnsupportedOperationException("Expected a per-vertex interface array");
                    }
                    vertexArray = false;
                    cursor = close + 1;
                    continue;
                }
                if (current.array || cursor + 2 >= end || !"]".equals(stage.tokens.get(cursor + 2).text)) {
                    throw new UnsupportedOperationException("Expected a constant one-dimensional uniform array");
                }
                current.array = true;
                current.count = Integer.parseInt(stage.tokens.get(cursor + 1).text);
                if (current.count <= 0) {
                    throw new IllegalArgumentException("Shader interface array size must be positive");
                }
                cursor += 3;
            } else if (",".equals(stage.tokens.get(cursor).text) && isNumeric(result) && cursor + 1 < end) {
                Declaration next = new Declaration();
                next.kind = result.kind;
                next.type = result.type;
                if (typeArray) {
                    next.array = true;
                    next.count = result.count;
                }
                next.name = stage.tokens.get(cursor + 1).text;
                next.start = result.start;
                next.end = result.end;
                declared.add(next);
                current = next;
                cursor += 2;
            } else {
                throw new UnsupportedOperationException("Unsupported uniform/interface declarator");
            }
        }
        for (int i = first; i + 2 < storage; i++) {
            if ("=".equals(stage.tokens.get(i + 1).text)) {
                if ("binding".equals(stage.tokens.get(i).text)) {
                    result.binding = Integer.parseInt(stage.tokens.get(i + 2).text);
                } else if ("location".equals(stage.tokens.get(i).text)) {
                    result.location = Integer.parseInt(stage.tokens.get(i + 2).text);
                }
            }
        }
        stage.declarations.addAll(declared);
    }
}
