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
package com.jme3.renderer.lwjgl.upscaling;

import com.jme3.math.Vector2f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.upscaling.TemporalUpscalingBackend;
import com.jme3.texture.Texture2D;
import com.jme3.util.BufferUtils;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/**
 * Shared FP32 AMD FSR2 pass sequence, history slots and constant layout for
 * the desktop providers. Backends own allocation, resource binding, dispatch
 * and barriers. Use the SPI on the render thread, with one instance per view.
 * <pre>{@code
 * // 第一步：先创建目标渲染上下文，再为当前视图选择匹配的后端。
 * TemporalUpscalingBackend fsr = ServiceLoader.load(TemporalUpscalingBackend.class)
 *         .stream().map(ServiceLoader.Provider::get)
 *         .filter(p -> "FSR2".equals(p.getAlgorithmId()) && p.supports(renderer))
 *         .findFirst().orElseThrow(() -> new UnsupportedOperationException("FSR2 unavailable"));
 * // 第二步：在渲染线程执行，切换相机或历史失效时设置 reset。
 * Texture2D result = fsr.reconstruct(manager, color, depth, motion, null, null,
 *         camera, jitter, tpf, outputWidth, outputHeight, .2f, reset);
 * // 第三步：消费输出，停止使用此视图后在原上下文关闭实例。
 * fsr.close();
 * }</pre>
 * @param <S> backend texture storage for one pass input or output
 */
public abstract class Fsr2Pipeline<S> implements TemporalUpscalingBackend {
    protected static final String ROOT = "/Common/FidelityFX/FSR2/";
    protected static final List<String> PASSES = List.of("compute_luminance_pyramid", "reconstruct_previous_depth",
            "depth_clip", "lock", "accumulate", "rcas");
    private static final List<String> RECONSTRUCTION = PASSES.subList(0, PASSES.size() - 1);
    protected final Map<String, S> surfaces = new LinkedHashMap<>();
    protected final Map<String, S> bindings = new HashMap<>();
    protected int rw, rh, ow, oh, frame;
    // Both providers consume each block synchronously into device-owned storage.
    private ByteBuffer scratch;
    private boolean sharpenOnOutput;

    /**
     * Selects the FPP variant before first use on the render thread. The
     * standalone SPI normally returns sharpened color. UpscalingPass consumes
     * unsharpened history immediately and runs RCAS while restoring alpha,
     * saving a full-resolution temporary and its write/read round trip.
     * <pre>{@code
     * // 第一步：普通应用只需添加 UpscalingPass，自动选择合并输出。
     * // 第二步：仅自定义 FPP 需要在首次重建前调用此方法，并用 Fsr2Output 合成。
     * pipeline.useOutputSharpening();
     * // 第三步：关闭时释放此实例。独立重建使用新的默认实例。
     * pipeline.close();
     * }</pre>
     */
    public final void useOutputSharpening() {
        if (!surfaces.isEmpty()) {
            throw new IllegalStateException("Select sharpening before allocating FSR2");
        }
        sharpenOnOutput = true;
    }

    protected final boolean sharpensOnOutput() {
        return sharpenOnOutput;
    }

    protected final List<String> activePasses() {
        return sharpenOnOutput ? RECONSTRUCTION : PASSES;
    }

    protected abstract void bindExternal(Renderer renderer, String name, Texture2D texture);
    protected abstract void constants(int index, ByteBuffer data);
    protected abstract void beforeDispatch();
    protected abstract void dispatch(String name, int x, int y);

    @Override
    public String getAlgorithmId() {
        return "FSR2";
    }

    private String expand(String file, Set<String> stack) throws IOException {
        if (file.equals("ffx_fsr2_force16_begin.h") || file.equals("ffx_fsr2_force16_end.h")) {
            return "";
        }
        if (!stack.add(file)) {
            return "";
        }
        String source;
        try (InputStream stream = getClass().getResourceAsStream(ROOT + file)) {
            if (stream == null) {
                throw new FileNotFoundException(file);
            }
            source = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        Matcher include = Pattern.compile("(?m)^\\s*#include\\s+\"([^\"]+)\".*$").matcher(source);
        StringBuffer expanded = new StringBuffer();
        while (include.find()) {
            include.appendReplacement(expanded, Matcher.quoteReplacement(expand(include.group(1), stack)));
        }
        include.appendTail(expanded);
        stack.remove(file);
        return expanded.toString();
    }

    protected final String shaderSource(String pass) {
        try {
            String source = expand("ffx_fsr2_" + pass + "_pass.glsl", new HashSet<>());
            source = source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
            source = source.replaceAll("(?m)^\\s*#version.*$", "")
                    .replaceAll("(?m)^\\s*#extension GL_(GOOGLE_include_directive|EXT_samplerless_texture_functions|EXT_shader_image_load_formatted).*$", "");
            Matcher layouts = Pattern.compile("layout\\s*\\(([^)]*)\\)").matcher(source);
            StringBuffer rewritten = new StringBuffer();
            while (layouts.find()) {
                List<String> parts = new ArrayList<>();
                for (String part : layouts.group(1).split(",")) {
                    if (!part.trim().startsWith("set") && !part.trim().startsWith("binding")) {
                        parts.add(part.trim());
                    }
                }
                layouts.appendReplacement(rewritten, Matcher.quoteReplacement(parts.isEmpty() ? "" : "layout(" + String.join(",", parts) + ")"));
            }
            layouts.appendTail(rewritten);
            source = rewritten.toString().replaceAll("(?m)^\\s*uniform sampler s_\\w+;", "");
            source = source.replaceAll("(uniform\\s+u?)texture2D(\\s+)(\\w+)(\\s*;)", "$1sampler2D$2$3$4");
            Matcher declarations = Pattern.compile("uniform\\s+(u?sampler2D)\\s+(\\w+)\\s*;").matcher(source);
            StringBuffer samplersSource = new StringBuffer();
            while (declarations.find()) {
                declarations.appendReplacement(samplersSource, Matcher.quoteReplacement(declarations.group()
                        + "\nuniform " + declarations.group(1) + " " + declarations.group(2) + "_linear;"));
            }
            declarations.appendTail(samplersSource);
            source = samplersSource.toString()
                    .replaceAll("sampler2D\\((\\w+),\\s*s_LinearClamp\\)", "$1_linear")
                    .replaceAll("sampler2D\\((\\w+),\\s*s_PointClamp\\)", "$1")
                    .replaceAll("(?m)^(\\s*)(writeonly uniform image2D\\s+rw_upscaled_output;)", "$1layout(rgba16f) $2");
            source = source.replace("layout(rgba16)", "layout(rgba16f)")
                    .replaceAll("layout\\(r16f\\)(\\s*writeonly uniform image2D\\s+rw_dilatedDepth)", "layout(r32f)$1");
            source = source.replace("FfxUInt32 bitfieldInsert(", "FfxUInt32 jmeInsertBits(")
                    .replace("bitfieldExtract(", "jmeExtractBits(")
                    .replace("return jmeExtractBits(src, FfxInt32(off), FfxInt32(bits));",
                            "return bitfieldExtract(src, FfxInt32(off), FfxInt32(bits));");
            source = "#version 430\n#define FFX_GPU 1\n#define FFX_GLSL 1\n#define FFX_HALF 0\n"
                    + "#define FFX_FSR2_OPTION_LOW_RESOLUTION_MOTION_VECTORS 1\n"
                    + "#define FFX_FSR2_OPTION_HDR_COLOR_INPUT 1\n#define FFX_FSR2_OPTION_APPLY_SHARPENING 1\n"
                    + "#define FFX_FSR2_OPTION_INVERTED_DEPTH 0\n#define FFX_FSR2_OPTION_JITTERED_MOTION_VECTORS 0\n" + source;
            return source;
        } catch (IOException exception) {
            throw new IllegalStateException("Missing FSR2 shader source", exception);
        }
    }

    protected final void map(String name, S surface) {
        bindings.put("r_" + name, surface);
        bindings.put("rw_" + name, surface);
    }

    protected final void validateInputs(Texture2D color, Texture2D depth, Texture2D motion,
            Texture2D reactive, Texture2D composition, Camera camera, int outputWidth, int outputHeight) {
        int width = color.getImage().getWidth();
        int height = color.getImage().getHeight();
        if (width < 1 || height < 1 || outputWidth < width || outputHeight < height
                || color.getImage().getMultiSamples() > 1 || camera.isParallelProjection()) {
            throw new IllegalArgumentException("FSR2 requires perspective, single-sample inputs and output >= render size");
        }
        for (Texture2D input : new Texture2D[]{depth, motion, reactive, composition}) {
            if (input != null && (input.getImage().getWidth() != width || input.getImage().getHeight() != height
                    || input.getImage().getMultiSamples() > 1)) {
                throw new IllegalArgumentException("FSR2 depth, motion and masks must match render dimensions");
            }
        }
    }

    protected final void execute(Renderer renderer, Texture2D color, Texture2D depth, Texture2D motion,
            Texture2D reactive, Texture2D composition, Camera camera, Vector2f jitterPixels,
            float deltaSeconds, float sharpness) {
        // Both backends clear bindings when freeing or resizing the surfaces.
        if (bindings.isEmpty()) {
            for (Map.Entry<String, S> item : surfaces.entrySet()) {
                map(item.getKey(), item.getValue());
            }
            bindings.put("rw_img_mip_shading_change", surfaces.get("imgMips"));
            bindings.put("rw_img_mip_5", surfaces.get("imgMips"));
        }
        boolean even = (frame & 1) == 0;
        S current = surfaces.get(even ? "internal0" : "internal1");
        bindings.put("r_lock_status", surfaces.get(even ? "lock1" : "lock0"));
        bindings.put("rw_lock_status", surfaces.get(even ? "lock0" : "lock1"));
        bindings.put("r_internal_upscaled_color", surfaces.get(even ? "internal1" : "internal0"));
        bindings.put("rw_internal_upscaled_color", current);
        map("rcas_input", current);
        bindings.put("r_luma_history", surfaces.get(even ? "luma1" : "luma0"));
        bindings.put("rw_luma_history", surfaces.get(even ? "luma0" : "luma1"));
        map("dilated_motion_vectors", surfaces.get(even ? "motion0" : "motion1"));
        map("previous_dilated_motion_vectors", surfaces.get(even ? "motion1" : "motion0"));
        bindExternal(renderer, "input_color_jittered", color);
        bindExternal(renderer, "input_depth", depth);
        bindExternal(renderer, "input_motion_vectors", motion);
        if (reactive != null) {
            bindExternal(renderer, "reactive_mask", reactive);
        } else {
            map("reactive_mask", surfaces.get("zero"));
        }
        if (composition != null) {
            bindExternal(renderer, "transparency_and_composition_mask", composition);
        } else {
            map("transparency_and_composition_mask", surfaces.get("zero"));
        }
        if (scratch == null) {
            scratch = BufferUtils.createByteBuffer(128);
        }
        ByteBuffer cb = scratch.clear();
        cb.putInt(rw).putInt(rh).putInt(rw).putInt(rh).putInt(ow).putInt(oh).putInt(rw).putInt(rh);
        cb.putInt(Math.max(1, rw / 32)).putInt(Math.max(1, rh / 32)).putInt(4).putInt(frame);
        float near = camera.getFrustumNear();
        float far = camera.getFrustumFar();
        cb.putFloat(far / (far - near)).putFloat(-far * near / (far - near));
        cb.putFloat(1 / camera.getProjectionMatrix().m00).putFloat(1 / camera.getProjectionMatrix().m11);
        cb.putFloat(jitterPixels.x).putFloat(jitterPixels.y);
        cb.putFloat(-1).putFloat(-1);
        cb.putFloat((float) rw / ow).putFloat((float) rh / oh);
        cb.putFloat(0).putFloat(0);
        cb.putFloat(1).putFloat(1).putFloat(1 / camera.getProjectionMatrix().m11);
        cb.putFloat(Math.max(1, (int) (8.0 * ow * ow / ((double) rw * rw))));
        cb.putFloat(Math.max(0, Math.min(1, deltaSeconds))).putFloat(1).putFloat(1);
        // Use the last std140 padding word to select the unmasked depth-clip path.
        cb.putInt(reactive == null && composition == null ? 0 : 1);
        constants(0, cb);
        int gx = (rw + 63) / 64;
        int gy = (rh + 63) / 64;
        ByteBuffer spd = scratch.clear();
        spd.putInt(Math.min(12, 31 - Integer.numberOfLeadingZeros(Math.max(rw, rh))))
                .putInt(gx * gy).putInt(0).putInt(0).putInt(rw).putInt(rh).putLong(0);
        constants(1, spd);
        if (!sharpenOnOutput) {
            ByteBuffer rcas = scratch.clear();
            rcas.putFloat((float) Math.pow(2, -(2 - 2 * sharpness))).putInt(0).putInt(0).putInt(0);
            constants(2, rcas);
        }
        beforeDispatch();
        for (String pass : activePasses()) {
            renderer.pushDebugGroup("FSR2/" + pass);
            try {
                int x = pass.equals("compute_luminance_pyramid") ? gx : pass.equals("rcas") ? (ow + 15) / 16
                        : pass.equals("accumulate") ? (ow + 7) / 8 : (rw + 7) / 8;
                int y = pass.equals("compute_luminance_pyramid") ? gy : pass.equals("rcas") ? (oh + 15) / 16
                        : pass.equals("accumulate") ? (oh + 7) / 8 : (rh + 7) / 8;
                dispatch(pass, x, y);
            } finally {
                renderer.popDebugGroup();
            }
        }
        frame++;
    }
}
