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
package com.jme3.renderer.rgi.pso;

import com.jme3.material.RenderState;
import com.jme3.material.RenderState.BlendFunc;
import com.jme3.material.RenderState.StencilOperation;
import com.jme3.material.RenderState.TestFunction;
import com.jme3.renderer.rgi.RGIGraphicsPipeline;
import com.jme3.renderer.rgi.RGIPipelineKey;
import com.jme3.renderer.rgi.RGIShaderProgram;
import com.jme3.renderer.rgi.RGIVertexLayout;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.texture.Image;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/**
 * Replayable graphics or compute pipeline inputs. The immutable description owns
 * expanded source and resolved state. It never retains program handles, devices,
 * draw parameters or attachment contents. Construction and I/O can run on any
 * thread. Prepare once per program and pipeline, outside draw submission.
 *
 * <p>The program key is SHA-256 of the versioned header, program mode and
 * canonical stages. The pipeline key hashes that 32-byte digest followed by the
 * pipeline kind and graphics fields. Both use the canonical field encodings of
 * {@link RGIPipelineKey}. A backend must separately check its compilation policy,
 * resource layout and device compatibility before reusing native binaries.
 * Version 1 admits a single compute stage or unique graphics stages including
 * a vertex stage, up to 32 color formats and 256 vertex attributes. Only replay
 * trusted sources. Structural checks do not validate shader code.</p>
 *
 * <p>This low-level example uses explicit stages. Applications normally declare
 * shaders in materials. No device state is changed by the codec. If the stored
 * description is missing, incompatible or invalid, use normal pipeline creation.</p>
 * <pre>{@code
 * // 第一步：在准备阶段保存已展开的着色器，同一程序的不同管线复用 program。
 * RGIShaderProgram.Descriptor shader = new RGIShaderProgram.Descriptor(
 *         new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430",
 *                 "void main(){gl_Position=vec4(0,0,0,1);}", ""),
 *         new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430",
 *                 "layout(location=0) out vec4 color; void main(){color=vec4(1);}", ""));
 * RGIPSODescriptor.Program program = RGIPSODescriptor.program(shader,
 *         RGIPSODescriptor.ProgramMode.EXPLICIT);
 * // 第二步：传入合并后的最终状态，这里关闭 alpha-to-coverage 和 sRGB 写入。
 * RGIGraphicsPipeline.Descriptor graphics = new RGIGraphicsPipeline.Descriptor(
 *         null, new RGIVertexLayout(), new RenderState(), RGIGraphicsPipeline.Topology.TRIANGLES,
 *         0, new Image.Format[]{Image.Format.RGBA8}, Image.Format.Depth, 1);
 * byte[] bytes = RGIPSODescriptor.graphics(program, graphics, false, false).encode();
 * // 第三步：从可信数据恢复。在设备线程创建资源，使用结束后按依赖逆序释放。
 * RGIPSODescriptor restored = RGIPSODescriptor.decode(bytes);
 * RGIShaderProgram handle = rgi.RGICreateShaderProgram(restored.shader());
 * try {
 *     RGIGraphicsPipeline pipeline = rgi.RGICreateGraphicsPipeline(restored.graphics(handle));
 *     rgi.RGIDestroyResource(pipeline);
 * } finally {
 *     rgi.RGIDestroyResource(handle);
 * }
 * // 第四步：计算管线只保存计算着色器，不继承图形状态。
 * RGIShaderProgram.Descriptor compute = new RGIShaderProgram.Descriptor(
 *         new RGIShaderProgram.Stage(ShaderType.Compute, "GLSL430",
 *                 "layout(local_size_x=1) in; void main(){}", ""));
 * byte[] computeBytes = RGIPSODescriptor.compute(compute, RGIPSODescriptor.ProgramMode.EXPLICIT).encode();
 * }</pre>
 */
public final class RGIPSODescriptor {
    /** Upper bound for one record including its source text. */
    public static final int MAX_ENCODED_BYTES = 16 * 1024 * 1024;

    private static final int MAGIC = 0x5250534f; // RPSO
    private static final int VERSION = 1;
    private static final int MAX_ATTRIBUTES = 256;
    private static final int MAX_COLORS = 32;

    /** Selects the source adaptation and resource binding policy on replay. */
    public enum ProgramMode {
        /** Explicit RGI program. */
        EXPLICIT,
        /** Imported material with conventional texture bindings. */
        IMPORTED,
        /** Imported material with indexed texture bindings. */
        INDEXED
    }

    /** Source and digest shared by pipelines that use the same program. */
    public static final class Program {
        private final RGIShaderProgram.Descriptor shader;
        private final ProgramMode mode;
        private final boolean compute;
        private final byte[] encoded;
        private final byte[] digest;
        private final String key;

        private Program(RGIShaderProgram.Descriptor shader, ProgramMode mode) {
            if (shader == null || mode == null) {
                throw new IllegalArgumentException("Shader and program mode are required");
            }
            RGIShaderProgram.Stage[] stages = shader.RGIStages();
            checkSize(stages.length, ShaderType.values().length);
            boolean vertex = false;
            boolean hasCompute = false;
            long characters = 0;
            for (RGIShaderProgram.Stage stage : stages) {
                hasCompute |= stage.type == ShaderType.Compute;
                vertex |= stage.type == ShaderType.Vertex;
                characters += (long) stage.language.length() + stage.source.length() + stage.defines.length();
            }
            if (hasCompute ? stages.length != 1 : !vertex) {
                throw new IllegalArgumentException("Expected a compute stage or a graphics program with a vertex stage");
            }
            checkSize(characters, MAX_ENCODED_BYTES);
            this.shader = shader;
            this.mode = mode;
            this.compute = hasCompute;
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes)) {
                out.writeInt(MAGIC);
                out.writeInt(VERSION);
                out.writeInt(RGIPipelineKey.ENCODING_VERSION);
                byte[] name = mode.name().getBytes(StandardCharsets.UTF_8);
                out.writeInt(name.length);
                out.write(name);
                RGIPipelineKey.writeShaders(out, shader);
            } catch (IOException failure) {
                throw new IllegalStateException(failure);
            }
            checkSize(bytes.size(), MAX_ENCODED_BYTES);
            encoded = bytes.toByteArray();
            digest = sha256().digest(encoded);
            key = hex(digest);
        }

        /** @return the cached program identity */
        public String key() {
            return key;
        }

        /** @return the immutable expanded shader description */
        public RGIShaderProgram.Descriptor shader() {
            return shader;
        }

        /** @return the source adaptation mode */
        public ProgramMode mode() {
            return mode;
        }

        /** @return true for a compute-only program */
        public boolean isCompute() {
            return compute;
        }
    }

    private final Program program;
    private final RGIGraphicsPipeline.Descriptor graphics;
    private final boolean alphaToCoverage;
    private final boolean srgbWrite;
    private final byte[] state;
    private final String key;

    private RGIPSODescriptor(Program program, RGIGraphicsPipeline.Descriptor graphics,
            boolean alphaToCoverage, boolean srgbWrite) {
        if (program == null || program.isCompute() != (graphics == null)) {
            throw new IllegalArgumentException("Shader stages do not match pipeline kind");
        }
        this.program = program;
        this.graphics = graphics;
        this.alphaToCoverage = alphaToCoverage;
        this.srgbWrite = srgbWrite;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeBoolean(program.isCompute());
            if (graphics != null) {
                out.writeBoolean(alphaToCoverage);
                out.writeBoolean(srgbWrite);
                RGIPipelineKey.writeGraphics(out, graphics);
            }
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
        checkSize(program.encoded.length + bytes.size(), MAX_ENCODED_BYTES);
        state = bytes.toByteArray();
        MessageDigest digest = sha256();
        digest.update(program.digest);
        key = hex(digest.digest(state));
    }

    /** Prepares and hashes immutable program inputs for reuse across pipelines. */
    public static Program program(RGIShaderProgram.Descriptor shader, ProgramMode mode) {
        return new Program(shader, mode);
    }

    /** Computes the program identity alone. Reuse {@link Program#key()} when available. */
    public static String shaderKey(RGIShaderProgram.Descriptor shader, ProgramMode mode) {
        return program(shader, mode).key();
    }

    /** Captures resolved graphics inputs, ignoring any source program handle. */
    public static RGIPSODescriptor graphics(RGIShaderProgram.Descriptor shader, ProgramMode mode,
            RGIGraphicsPipeline.Descriptor graphics, boolean alphaToCoverage, boolean srgbWrite) {
        return graphics(program(shader, mode), graphics, alphaToCoverage, srgbWrite);
    }

    /** Captures a graphics variant sharing a previously prepared program. */
    public static RGIPSODescriptor graphics(Program program, RGIGraphicsPipeline.Descriptor graphics,
            boolean alphaToCoverage, boolean srgbWrite) {
        if (graphics == null || graphics.vertexLayout == null) {
            throw new IllegalArgumentException("Graphics state and a vertex layout are required");
        }
        checkSize(graphics.vertexLayout.RGIAttributes().length, MAX_ATTRIBUTES);
        checkSize(graphics.RGIColorFormats().length, MAX_COLORS);
        return new RGIPSODescriptor(program, withProgram(graphics, null), alphaToCoverage, srgbWrite);
    }

    /** Captures one compute stage with no graphics state. */
    public static RGIPSODescriptor compute(RGIShaderProgram.Descriptor shader, ProgramMode mode) {
        return compute(program(shader, mode));
    }

    /** Captures a previously prepared compute program. */
    public static RGIPSODescriptor compute(Program program) {
        return new RGIPSODescriptor(program, null, false, false);
    }

    /** @return the cached lowercase SHA-256 pipeline identity */
    public String key() {
        return key;
    }

    /** @return the cached lowercase SHA-256 program identity */
    public String shaderKey() {
        return program.key();
    }

    /** @return the prepared program for reuse without rehashing the sources */
    public Program program() {
        return program;
    }

    /** @return true for compute and false for graphics */
    public boolean isCompute() {
        return program.isCompute();
    }

    /** @return the source adaptation mode */
    public ProgramMode mode() {
        return program.mode();
    }

    /** @return the immutable expanded shader description */
    public RGIShaderProgram.Descriptor shader() {
        return program.shader();
    }

    /**
     * Reconstructs the graphics description using the caller's program.
     *
     * @param program compatible program on the destination device, or null for inspection
     * @return graphics state, independent of the supplied program's lifetime
     * @throws IllegalStateException for a compute pipeline
     */
    public RGIGraphicsPipeline.Descriptor graphics(RGIShaderProgram program) {
        if (isCompute()) {
            throw new IllegalStateException("A compute pipeline has no graphics state");
        }
        return withProgram(graphics, program);
    }

    private static RGIGraphicsPipeline.Descriptor withProgram(RGIGraphicsPipeline.Descriptor source,
            RGIShaderProgram program) {
        if (source.program == program) {
            return source;
        }
        return new RGIGraphicsPipeline.Descriptor(program, source.vertexLayout, source.RGIRenderState(),
                source.topology, source.patchVertices, source.RGIColorFormats(), source.depthFormat, source.samples);
    }

    /** @return the resolved alpha-to-coverage choice, always false for compute */
    public boolean alphaToCoverage() {
        return alphaToCoverage;
    }

    /** @return the resolved sRGB write choice, always false for compute */
    public boolean srgbWrite() {
        return srgbWrite;
    }

    /** @return an independent, versioned byte array including the program sources */
    public byte[] encode() {
        int prefix = program.encoded.length;
        byte[] result = Arrays.copyOf(program.encoded, prefix + state.length);
        System.arraycopy(state, 0, result, prefix, state.length);
        return result;
    }

    /**
     * Restores a single canonical record without creating resources.
     *
     * @param bytes the complete bytes returned by {@link #encode()}
     * @return a validated immutable description
     * @throws IOException for unsupported versions, invalid fields or trailing data
     */
    public static RGIPSODescriptor decode(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length > MAX_ENCODED_BYTES) {
            throw new IOException("Invalid PSO record size");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION
                    || in.readInt() != RGIPipelineKey.ENCODING_VERSION) {
                throw new IOException("Unsupported PSO record");
            }
            ProgramMode mode = readEnum(in, ProgramMode.class);
            RGIShaderProgram.Stage[] stages = new RGIShaderProgram.Stage[
                    checkSize(in.readInt(), ShaderType.values().length)];
            for (int i = 0; i < stages.length; i++) {
                stages[i] = new RGIShaderProgram.Stage(readEnum(in, ShaderType.class),
                        readText(in), readText(in), readText(in));
            }
            Program program = program(new RGIShaderProgram.Descriptor(stages), mode);
            RGIPSODescriptor result;
            if (in.readBoolean()) {
                result = compute(program);
            } else {
                boolean alphaToCoverage = in.readBoolean();
                boolean srgbWrite = in.readBoolean();
                result = graphics(program, readGraphics(in), alphaToCoverage, srgbWrite);
            }
            // Reject non-canonical booleans, stage/location order and state
            // combinations that would otherwise normalize to another key.
            int prefix = program.encoded.length;
            if (in.available() != 0 || bytes.length != prefix + result.state.length
                    || !Arrays.equals(bytes, 0, prefix, program.encoded, 0, prefix)
                    || !Arrays.equals(bytes, prefix, bytes.length, result.state, 0, result.state.length)) {
                throw new IOException("Non-canonical PSO record");
            }
            return result;
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid PSO record", invalid);
        }
    }

    private static RGIGraphicsPipeline.Descriptor readGraphics(DataInputStream in) throws IOException {
        RGIGraphicsPipeline.Topology topology = readEnum(in, RGIGraphicsPipeline.Topology.class);
        int patchVertices = in.readInt();
        int samples = in.readInt();
        Image.Format[] colors = new Image.Format[checkSize(in.readInt(), MAX_COLORS)];
        for (int i = 0; i < colors.length; i++) {
            colors[i] = readEnum(in, Image.Format.class);
        }
        Image.Format depth = in.readBoolean() ? readEnum(in, Image.Format.class) : null;
        RGIVertexLayout.Attribute[] attributes = new RGIVertexLayout.Attribute[checkSize(in.readInt(), MAX_ATTRIBUTES)];
        for (int i = 0; i < attributes.length; i++) {
            attributes[i] = new RGIVertexLayout.Attribute(in.readInt(), in.readInt(),
                    readEnum(in, VertexBuffer.Type.class), readEnum(in, VertexBuffer.Format.class),
                    in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readBoolean());
        }
        return new RGIGraphicsPipeline.Descriptor(null, new RGIVertexLayout(attributes), readState(in),
                topology, patchVertices, colors, depth, samples);
    }

    private static RenderState readState(DataInputStream in) throws IOException {
        RenderState state = new RenderState();
        state.setWireframe(in.readBoolean());
        state.setFaceCullMode(readEnum(in, RenderState.FaceCullMode.class));
        state.setDepthWrite(in.readBoolean());
        state.setDepthTest(in.readBoolean());
        state.setColorWrite(in.readBoolean());
        state.setBlendEquation(readEnum(in, RenderState.BlendEquation.class));
        state.setBlendEquationAlpha(readEnum(in, RenderState.BlendEquationAlpha.class));
        state.setBlendMode(readEnum(in, RenderState.BlendMode.class));
        state.setPolyOffset(in.readFloat(), in.readFloat());
        if (!in.readBoolean()) {
            // Disabling polygon offset preserves the stored factor and units.
            state.setPolyOffset(0f, 0f);
        }
        boolean stencil = in.readBoolean();
        state.setLineWidth(in.readFloat());
        state.setDepthFunc(readEnum(in, TestFunction.class));
        state.setStencil(stencil,
                readEnum(in, StencilOperation.class), readEnum(in, StencilOperation.class),
                readEnum(in, StencilOperation.class), readEnum(in, StencilOperation.class),
                readEnum(in, StencilOperation.class), readEnum(in, StencilOperation.class),
                readEnum(in, TestFunction.class), readEnum(in, TestFunction.class));
        state.setFrontStencilReference(in.readInt());
        state.setBackStencilReference(in.readInt());
        state.setFrontStencilMask(in.readInt());
        state.setBackStencilMask(in.readInt());
        state.setCustomBlendFactors(readEnum(in, BlendFunc.class), readEnum(in, BlendFunc.class),
                readEnum(in, BlendFunc.class), readEnum(in, BlendFunc.class));
        return state;
    }

    private static int checkSize(long value, int maximum) {
        if (value < 0 || value > maximum) {
            throw new IllegalArgumentException("Invalid PSO field size: " + value);
        }
        return (int) value;
    }

    private static <T extends Enum<T>> T readEnum(DataInputStream in, Class<T> type) throws IOException {
        return Enum.valueOf(type, readText(in, 128));
    }

    private static String readText(DataInputStream in) throws IOException {
        return readText(in, MAX_ENCODED_BYTES);
    }

    private static String readText(DataInputStream in, int maximum) throws IOException {
        int length = in.readInt();
        byte[] utf8 = new byte[checkSize(length, Math.min(maximum, in.available()))];
        in.readFully(utf8);
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(utf8)).toString();
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is required for PSO keys", failure);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder value = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            value.append(Character.forDigit((b & 255) >>> 4, 16));
            value.append(Character.forDigit(b & 15, 16));
        }
        return value.toString();
    }
}
