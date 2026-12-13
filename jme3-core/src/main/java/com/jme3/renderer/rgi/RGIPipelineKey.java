/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors may
 *   be used to endorse or promote products derived from this software without
 *   specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.rgi;

import com.jme3.material.RenderState;
import com.jme3.texture.Image;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Objects;

/**
 * Immutable, versioned content identity for an explicitly described graphics
 * pipeline. The key owns only its SHA-256 digest and manifest string; it owns no
 * device resources. Creation is a preparation/asset-load operation, never a
 * per-draw operation. Creating a key does not enable PSO collection or prewarming.
 * For a replayable, device-independent description use
 * {@link com.jme3.renderer.rgi.pso.RGIPSODescriptor}.
 *
 * <p>Inputs include expanded shader text, defines, language and stage; fixed
 * render state, vertex declaration, topology, patch size, attachment formats and
 * samples; and explicit compile-profile and resource-layout fingerprints. The
 * opaque program handle is ignored: the caller must supply the actual source
 * descriptor used by that program. Native IDs, object hashes, resource contents,
 * viewport dimensions and per-draw uniform values never enter the key.</p>
 *
 * <p>The compile profile must identify relevant compiler versions/options,
 * backend source transformations, capability fallbacks, specialization and
 * fixed/dynamic-state policy. The layout fingerprint must identify resource
 * kinds, bindings, visibility, sizes/array counts and layout policy/version.
 * These are required caller-supplied stable identities, not discovered from
 * currently bound textures. Device-specific binary-cache compatibility remains
 * separate from this content key.</p>
 *
 * <p>Resolve Material/technique/additional RenderState merging before constructing
 * the pipeline descriptor. Apply flags and cachedHashCode are merge/cache metadata
 * and are ignored. All stored fixed-state values are conservatively included,
 * even when a related feature is disabled. This may produce extra keys but avoids
 * omitting latent state; deprecated constant alpha-test/point-sprite accessors
 * add no state. The key does not prove that the backend supports the descriptor.</p>
 *
 * <p>Encoding version 1 uses length-prefixed UTF-8 strings, big-endian signed
 * 32-bit integers, one-byte booleans and IEEE-754 float bits. Non-finite floats
 * and malformed UTF-16 strings are rejected; signed zero remains distinct.
 * Enum names, never ordinals, are encoded. Shader stages sort by type name;
 * vertex attributes sort by location. Duplicate stage types or locations are
 * rejected. Attachment order is preserved. Shader text/defines retain exact
 * whitespace and line endings; defines are not reordered. Changes to the schema
 * or normalization rules require a new encoding version.</p>
 *
 * <pre>{@code
 * // 第一步：在资产准备阶段取得已展开 import 的实际 shader 文本。
 * RGIShaderProgram.Descriptor shaders = new RGIShaderProgram.Descriptor(
 *         new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430",
 *                 "layout(location=0) in vec3 inPosition;"
 *                 + "void main(){gl_Position=vec4(inPosition,1);}", ""),
 *         new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430",
 *                 "layout(location=0) out vec4 color; void main(){color=vec4(1);}", ""));
 * // 第二步：先合并状态；已知最终值时也可直接构造 resolved。
 * RenderState additional = RenderState.ADDITIONAL.clone();
 * additional.setDepthWrite(false);
 * RenderState resolved = RenderState.DEFAULT.copyMergedTo(additional, new RenderState());
 * RGIVertexLayout layout = new RGIVertexLayout(new RGIVertexLayout.Attribute(
 *         0, 0, VertexBuffer.Type.Position, VertexBuffer.Format.Float, 3, 12, 0, 0, false));
 * RGIGraphicsPipeline.Descriptor graphics = new RGIGraphicsPipeline.Descriptor(
 *         null, layout, resolved, RGIGraphicsPipeline.Topology.TRIANGLES, 0,
 *         new Image.Format[]{Image.Format.RGBA8}, Image.Format.Depth, 1);
 * // 第三步：明确编译与资源布局版本；null program 允许在编译前生成内容 key。
 * RGIPipelineKey key = RGIPipelineKey.forGraphics(shaders, graphics,
 *         "example-opengl-glsl430-compiler-v1-fixed-state-v1", "example-layout-v1:no-resources");
 * String manifestId = key.toString();
 * byte[] digestCopy = key.getSha256();
 * // 第四步：底层编解码器也可以只写规范化字段，版本和外层格式由调用方管理。
 * ByteArrayOutputStream bytes = new ByteArrayOutputStream();
 * try (DataOutputStream output = new DataOutputStream(bytes)) {
 *     RGIPipelineKey.writeShaders(output, shaders);
 *     RGIPipelineKey.writeGraphics(output, graphics);
 * }
 * // 第五步：改变任一输入后生成新 key；旧 key 不变，无需 close。
 * // 同一组输入可在任意线程计算，但读取时不得并发修改来源数据。
 * // 不把 key 创建加入 Draw 热路径；该调用本身不触发收集、预热或后端切换。
 * }</pre>
 */
public final class RGIPipelineKey {
    /** Canonical binary schema version; persist it with any stored digest. */
    public static final int ENCODING_VERSION = 1;
    private static final String DOMAIN = "jMonkeyEngine/RGI/GraphicsPipeline";
    private final byte[] sha256;
    private final String manifestId;

    private RGIPipelineKey(byte[] sha256) {
        this.sha256 = sha256;
        char[] hex = new char[sha256.length * 2];
        char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < sha256.length; i++) {
            int value = sha256[i] & 0xff;
            hex[i * 2] = digits[value >>> 4];
            hex[i * 2 + 1] = digits[value & 15];
        }
        manifestId = "rgi-graphics-v" + ENCODING_VERSION + ":sha256:" + new String(hex);
    }

    /**
     * Computes a stable graphics content key, without touching a device.
     * The supplied source descriptor must correspond to {@code graphics.program};
     * that handle itself is neither inspected nor required to be non-null.
     *
     * @param shaders actual expanded source and define strings
     * @param graphics descriptor containing fully resolved fixed state and an explicit vertex layout
     * @param compileProfile stable, nonblank compiler/backend-policy identity
     * @param resourceLayoutFingerprint stable, nonblank resource-layout identity
     * @return an immutable key, independent of input object identity
     * @throws IllegalArgumentException for ambiguous declarations, invalid text/floats or empty fingerprints
     */
    public static RGIPipelineKey forGraphics(RGIShaderProgram.Descriptor shaders,
            RGIGraphicsPipeline.Descriptor graphics, String compileProfile, String resourceLayoutFingerprint) {
        Objects.requireNonNull(shaders, "shaders");
        Objects.requireNonNull(graphics, "graphics");
        requireFingerprint(compileProfile, "compileProfile");
        requireFingerprint(resourceLayoutFingerprint, "resourceLayoutFingerprint");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (DataOutputStream output = new DataOutputStream(
                    new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
                writeString(output, DOMAIN);
                output.writeInt(ENCODING_VERSION);
                writeString(output, compileProfile);
                writeString(output, resourceLayoutFingerprint);
                writeShaders(output, shaders);
                writeGraphics(output, graphics);
            }
            return new RGIPipelineKey(digest.digest());
        } catch (IOException | NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Required SHA-256 canonical encoder is unavailable", failure);
        }
    }

    /** @return an independent copy of the 32 digest bytes */
    public byte[] getSha256() {
        return sha256.clone();
    }

    /** @return a versioned lowercase SHA-256 identity suitable for a future manifest */
    @Override
    public String toString() {
        return manifestId;
    }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof RGIPipelineKey
                && Arrays.equals(sha256, ((RGIPipelineKey) other).sha256);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(sha256);
    }

    /**
     * Writes the canonical stage fields of {@link #ENCODING_VERSION}. This
     * low-level operation omits the header and leaves the stream open.
     *
     * @param output caller-owned stream
     * @param descriptor expanded shader stages
     * @throws IOException on a write failure
     */
    public static void writeShaders(DataOutputStream output, RGIShaderProgram.Descriptor descriptor) throws IOException {
        RGIShaderProgram.Stage[] stages = descriptor.RGIStages();
        Arrays.sort(stages, Comparator.comparing(stage -> stage.type.name()));
        output.writeInt(stages.length);
        String previous = null;
        for (RGIShaderProgram.Stage stage : stages) {
            String type = stage.type.name();
            if (type.equals(previous)) {
                throw new IllegalArgumentException("Duplicate shader stage: " + type);
            }
            writeString(output, type);
            writeString(output, stage.language);
            writeString(output, stage.source);
            writeString(output, stage.defines);
            previous = type;
        }
    }

    /**
     * Writes the canonical graphics fields of {@link #ENCODING_VERSION}. This
     * low-level operation omits the header and program and leaves the stream open.
     *
     * @param output caller-owned stream
     * @param graphics resolved pipeline state with an explicit vertex layout
     * @throws IOException on a write failure
     */
    public static void writeGraphics(DataOutputStream output, RGIGraphicsPipeline.Descriptor graphics) throws IOException {
        if (graphics.vertexLayout == null) {
            throw new IllegalArgumentException("An explicit vertex declaration is required");
        }
        writeEnum(output, graphics.topology);
        output.writeInt(graphics.patchVertices);
        output.writeInt(graphics.samples);
        Image.Format[] colors = graphics.RGIColorFormats();
        output.writeInt(colors.length);
        for (Image.Format format : colors) {
            if (format == null || format.isDepthFormat()) {
                throw new IllegalArgumentException("Invalid color attachment format");
            }
            writeEnum(output, format);
        }
        output.writeBoolean(graphics.depthFormat != null);
        if (graphics.depthFormat != null) {
            if (!graphics.depthFormat.isDepthFormat()) {
                throw new IllegalArgumentException("Invalid depth attachment format");
            }
            writeEnum(output, graphics.depthFormat);
        }
        writeVertexLayout(output, graphics.vertexLayout);
        writeRenderState(output, graphics.RGIRenderState());
    }

    private static void writeVertexLayout(DataOutputStream output, RGIVertexLayout layout) throws IOException {
        RGIVertexLayout.Attribute[] attributes = layout.RGIAttributes();
        Arrays.sort(attributes, Comparator.comparingInt(attribute -> attribute.location));
        output.writeInt(attributes.length);
        int previous = -1;
        for (RGIVertexLayout.Attribute attribute : attributes) {
            if (attribute.location == previous) {
                throw new IllegalArgumentException("Duplicate vertex location: " + attribute.location);
            }
            output.writeInt(attribute.location);
            output.writeInt(attribute.binding);
            writeEnum(output, attribute.semantic);
            writeEnum(output, attribute.format);
            output.writeInt(attribute.components);
            output.writeInt(attribute.stride);
            output.writeInt(attribute.offset);
            output.writeInt(attribute.instanceSpan);
            output.writeBoolean(attribute.normalized);
            previous = attribute.location;
        }
    }

    private static void writeRenderState(DataOutputStream output, RenderState state) throws IOException {
        output.writeBoolean(state.isWireframe());
        writeEnum(output, state.getFaceCullMode());
        output.writeBoolean(state.isDepthWrite());
        output.writeBoolean(state.isDepthTest());
        output.writeBoolean(state.isColorWrite());
        writeEnum(output, state.getBlendEquation());
        writeEnum(output, state.getBlendEquationAlpha());
        writeEnum(output, state.getBlendMode());
        writeFloat(output, state.getPolyOffsetFactor());
        writeFloat(output, state.getPolyOffsetUnits());
        output.writeBoolean(state.isPolyOffset());
        output.writeBoolean(state.isStencilTest());
        writeFloat(output, state.getLineWidth());
        writeEnum(output, state.getDepthFunc());
        writeEnum(output, state.getFrontStencilStencilFailOperation());
        writeEnum(output, state.getFrontStencilDepthFailOperation());
        writeEnum(output, state.getFrontStencilDepthPassOperation());
        writeEnum(output, state.getBackStencilStencilFailOperation());
        writeEnum(output, state.getBackStencilDepthFailOperation());
        writeEnum(output, state.getBackStencilDepthPassOperation());
        writeEnum(output, state.getFrontStencilFunction());
        writeEnum(output, state.getBackStencilFunction());
        output.writeInt(state.getFrontStencilReference());
        output.writeInt(state.getBackStencilReference());
        output.writeInt(state.getFrontStencilMask());
        output.writeInt(state.getBackStencilMask());
        writeEnum(output, state.getCustomSfactorRGB());
        writeEnum(output, state.getCustomDfactorRGB());
        writeEnum(output, state.getCustomSfactorAlpha());
        writeEnum(output, state.getCustomDfactorAlpha());
    }

    private static void writeFloat(DataOutputStream output, float value) throws IOException {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException("Fixed pipeline state must contain finite floats");
        }
        output.writeInt(Float.floatToIntBits(value));
    }

    private static void writeEnum(DataOutputStream output, Enum<?> value) throws IOException {
        if (value == null) {
            throw new IllegalArgumentException("Fixed pipeline enum value is required");
        }
        writeString(output, value.name());
    }

    private static void requireFingerprint(String value, String name) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(name + " must be nonblank and explicitly versioned by the caller");
        }
    }

    private static void writeString(DataOutputStream output, String value) throws IOException {
        // UTF-8 replacement of an unpaired surrogate would alias distinct inputs.
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (Character.isHighSurrogate(character)) {
                if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i))) {
                    throw new IllegalArgumentException("Malformed UTF-16 in pipeline identity");
                }
            } else if (Character.isLowSurrogate(character)) {
                throw new IllegalArgumentException("Malformed UTF-16 in pipeline identity");
            }
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        output.writeInt(bytes.length);
        output.write(bytes);
    }
}
