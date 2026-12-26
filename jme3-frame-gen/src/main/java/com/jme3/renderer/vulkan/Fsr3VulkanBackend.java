/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.math.Vector2f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.TextureUnitException;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.renderer.upscaling.TemporalUpscalingBackend;
import com.jme3.renderer.vulkan.Fsr2VulkanBackend.Surface;
import com.jme3.shader.Shader;
import com.jme3.shader.ShaderBufferBlock;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Vulkan provider for AMD's FSR 3.1.4 upscaler. One context per viewport.
 * Uses the existing compute abstraction and does not own a presentation chain.
 * Use UpscalingPass in applications. The low-level SPI requires the render
 * thread, single-sample linear HDR, ordinary depth and unjittered UV motion.
 * <pre>{@code
 * // 第一步：在渲染线程选择 Vulkan 超分。缺少必要能力时由调用方保留原有抗锯齿。
 * Fsr3VulkanBackend fsr = new Fsr3VulkanBackend();
 * if (fsr.supports(renderManager.getRenderer())) {
 *     // 第二步：每帧传入同尺寸的颜色、深度、速度，首次渲染及切镜时重置历史。
 *     Texture2D result = fsr.reconstruct(renderManager, color, depth, velocity,
 *             null, null, camera, jitterPixels, tpf, width, height, .2f, cameraCut);
 *     // 在本帧消费 result。下一帧复用 fsr，尺寸变化时自动重建。
 * }
 * // 第三步：移除视口或切换算法时在渲染线程释放。
 * fsr.close();
 * }</pre>
 */
public final class Fsr3VulkanBackend implements TemporalUpscalingBackend {
    private static final String ROOT = "/Common/FidelityFX/FSR3/";
    private static final Pattern INCLUDE = Pattern.compile("(?m)^[ \\t]*#include\\s+\"([\\w.]+)\".*$");
    private static final String[] BLOCKS = {"m_cbFSR3UPSCALER_t", "m_cbSPD_t", "m_cbRCAS_t"};
    private final BufferObject[] constants = new BufferObject[3];
    private final Map<String, Surface> owned = new HashMap<>();
    private final Map<String, Surface> inputs = new HashMap<>();
    private final Map<String, Surface> bindings = new HashMap<>();
    private final List<Kernel> passes = new ArrayList<>();
    private final TextureImage[] mips = new TextureImage[6];
    private RGIRenderer renderer;
    private VulkanLegacyAdapter adapter;
    private int rw, rh, ow, oh, frame;
    private float previousX, previousY;

    private static final class Kernel {
        final Shader shader = new Shader();
        final String label;
        final int groupsX, groupsY;
        String[] textures;
        boolean[] linear;
        String[] images;

        Kernel(String pass, int width, int height, int size) {
            label = "FSR3/" + pass;
            groupsX = (width + size - 1) / size;
            groupsY = (height + size - 1) / size;
        }
    }

    @Override
    public String getAlgorithmId() {
        return "FSR3";
    }

    @Override
    public boolean supports(Renderer candidate) {
        return candidate instanceof RGIRenderer
                && ((RGIRenderer) candidate).getRGI() instanceof VulkanLegacyAdapter
                && ((VulkanLegacyAdapter) ((RGIRenderer) candidate).getRGI()).supportsTemporalReconstruction()
                && candidate.getCaps().contains(Caps.FloatTextureFilter)
                && candidate.getCaps().contains(Caps.HalfFloatTextureFilter);
    }

    private static String source(String name, Map<String, String> sources) throws IOException {
        String cached = sources.get(name);
        if (cached != null) {
            return cached;
        }
        String body;
        try (InputStream in = Fsr3VulkanBackend.class.getResourceAsStream(ROOT + name)) {
            if (in == null) {
                throw new IOException("Missing FSR3 shader " + name);
            }
            body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        // JME supplies the GLSL version. All permutations live in the shader files.
        Matcher matcher = INCLUDE.matcher(body.replaceAll("(?m)^#version.*$", ""));
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(result, Matcher.quoteReplacement(source(matcher.group(1), sources)));
        }
        matcher.appendTail(result);
        String expanded = result.toString();
        sources.put(name, expanded);
        return expanded;
    }

    private void kernel(Map<String, String> sources, String name, int width, int height, int size)
            throws IOException {
        Kernel pass = new Kernel(name, width, height, size);
        passes.add(pass);
        Shader shader = pass.shader;
        shader.addSource(Shader.ShaderType.Compute, pass.label,
                source("ffx_fsr3upscaler_" + name + "_pass.glsl", sources), "", "GLSL430");
        List<String> textures = adapter.computeResources(shader, false);
        List<String> images = adapter.computeResources(shader, true);
        for (int i = 0; i < BLOCKS.length; i++) {
            shader.getBufferBlock(BLOCKS[i]).setBufferObject(
                    ShaderBufferBlock.BufferType.UniformBufferObject, constants[i]);
        }
        pass.textures = new String[textures.size()];
        pass.linear = new boolean[textures.size()];
        for (int i = 0; i < textures.size(); i++) {
            String uniform = textures.get(i);
            shader.getUniform(uniform).setValue(VarType.Int, i);
            pass.linear[i] = uniform.endsWith("_linear");
            pass.textures[i] = uniform.substring(2, uniform.length() - (pass.linear[i] ? 7 : 0));
        }
        pass.images = new String[images.size()];
        for (int i = 0; i < images.size(); i++) {
            String uniform = images.get(i);
            shader.getUniform(uniform).setValue(VarType.Int, i);
            pass.images[i] = uniform.substring(2);
        }
    }

    private void clear(String name, float red, float green) {
        adapter.clearStorageImage(owned.get(name).point, red, green);
    }

    private Surface surface(String name, int width, int height, Image.Format format) {
        Surface value = new Surface(new Image(format, width, height, (ByteBuffer) null),
                "spd_mips".equals(name), true);
        owned.put(name, value);
        bindings.put("r_" + name, value);
        bindings.put("rw_" + name, value);
        clear(name, 0, 0);
        return value;
    }

    private void allocate() throws IOException {
        int halfWidth = Math.max(1, rw / 2);
        int halfHeight = Math.max(1, rh / 2);
        int[] sizes = {160, 32, 16};
        for (int i = 0; i < sizes.length; i++) {
            constants[i] = new BufferObject();
            constants[i].initializeEmpty(sizes[i]);
        }
        Map<String, String> sources = new HashMap<>();
        kernel(sources, "prepare_inputs", rw, rh, 8);
        kernel(sources, "luma_pyramid", rw, rh, 64);
        kernel(sources, "shading_change_pyramid", rw, rh, 64);
        kernel(sources, "shading_change", halfWidth, halfHeight, 8);
        kernel(sources, "prepare_reactivity", rw, rh, 8);
        kernel(sources, "luma_instability", rw, rh, 8);
        kernel(sources, "accumulate", ow, oh, 8);
        kernel(sources, "rcas", ow, oh, 16);

        surface("input_exposure", 1, 1, Image.Format.RG32F);
        clear("input_exposure", 1, 1);
        surface("zero", 1, 1, Image.Format.RGBA8);
        surface("frame_info", 1, 1, Image.Format.RGBA32F);
        surface("spd_global_atomic", 1, 1, Image.Format.R32UI);
        Surface pyramid = surface("spd_mips", halfWidth, halfHeight, Image.Format.RG16F);
        for (int i = 0; i < mips.length; i++) {
            if ((Math.max(halfWidth, halfHeight) >> i) > 0) {
                mips[i] = new TextureImage(pyramid.point, i, -1);
            } else {
                // Small inputs do not have a complete six-level SPD chain.
                mips[i] = surface("tail" + i, 1, 1, Image.Format.RG16F).storage;
            }
        }
        surface("reconstructed_previous_nearest_depth", rw, rh, Image.Format.R32UI);
        surface("dilated_motion_vectors", rw, rh, Image.Format.RG16F);
        surface("dilated_depth", rw, rh, Image.Format.R32F);
        surface("dilated_reactive_masks", rw, rh, Image.Format.RGBA8);
        surface("farthest_depth", rw, rh, Image.Format.R16F);
        surface("farthest_depth_mip1", halfWidth, halfHeight, Image.Format.R16F);
        surface("shading_change", halfWidth, halfHeight, Image.Format.RGBA8);
        surface("luma_instability", rw, rh, Image.Format.R16F);
        surface("new_locks", ow, oh, Image.Format.RGBA8);
        for (int i = 0; i < 2; i++) {
            surface("luma" + i, rw, rh, Image.Format.R16F);
            surface("accumulation" + i, rw, rh, Image.Format.RGBA8);
            surface("luma_history" + i, rw, rh, Image.Format.RGBA8);
            surface("internal_upscaled_color" + i, ow, oh, Image.Format.RGBA16F);
        }
        surface("upscaled_output", ow, oh, Image.Format.RGBA16F);
    }

    private void input(String name, Texture2D texture) {
        if (texture == null) {
            bindings.put(name, owned.get("zero"));
            return;
        }
        Surface view = inputs.get(name);
        Image image = texture.getImage();
        if (view == null) {
            view = new Surface(image, false, false);
            inputs.put(name, view);
        } else if (view.point.getImage() != image) {
            view.point.setImage(image);
            view.linear.setImage(image);
        }
        bindings.put(name, view);
    }

    private void history(String name, boolean even) {
        bindings.put("r_" + name, owned.get(name + (even ? "1" : "0")));
        bindings.put("rw_" + name, owned.get(name + (even ? "0" : "1")));
    }

    private void updateConstants(Camera camera, Vector2f jitter, float seconds, float sharpness) {
        // std140 layout in ffx_fsr3upscaler_callbacks_glsl.h. A resize resets
        // history, so previous and maximum dimensions equal current dimensions.
        ByteBuffer cb = constants[0].getData().clear();
        cb.putInt(rw).putInt(rh).putInt(rw).putInt(rh);
        cb.putInt(ow).putInt(oh).putInt(ow).putInt(oh);
        cb.putInt(rw).putInt(rh).putInt(ow).putInt(oh);
        float near = camera.getFrustumNear();
        float far = camera.getFrustumFar();
        float tanHalfFov = 1 / camera.getProjectionMatrix().m00;
        cb.putFloat(far / (far - near)).putFloat(-far * near / (far - near));
        cb.putFloat(tanHalfFov).putFloat(1 / camera.getProjectionMatrix().m11);
        cb.putFloat(jitter.x).putFloat(jitter.y).putFloat(previousX).putFloat(previousY);
        cb.putFloat(-1).putFloat(-1).putFloat((float) rw / ow).putFloat((float) rh / oh);
        cb.putFloat(0).putFloat(0).putFloat(tanHalfFov);
        cb.putFloat(Math.max(1, (int) (8.0 * ow * ow / ((double) rw * rw))));
        cb.putFloat(Math.max(0, Math.min(1, seconds))).putFloat(1).putFloat(1).putFloat(frame);
        cb.putFloat(1).putFloat(1).putFloat(1).putFloat(1f / 3);
        cb.putFloat(-1f / 3).putFloat(0).putFloat(0).putFloat(0).flip();
        constants[0].setUpdateNeeded();

        if (frame == 0) {
            ByteBuffer spd = constants[1].getData().clear();
            spd.putInt(Math.min(12, 31 - Integer.numberOfLeadingZeros(Math.max(rw, rh))));
            spd.putInt(((rw + 63) / 64) * ((rh + 63) / 64)).putInt(0).putInt(0);
            spd.putInt(rw).putInt(rh).putLong(0).flip();
            constants[1].setUpdateNeeded();
        }
        ByteBuffer rcas = constants[2].getData().clear();
        rcas.putFloat((float) Math.pow(2, 2 * sharpness - 2)).putInt(0).putLong(0).flip();
        constants[2].setUpdateNeeded();
    }

    private void dispatch(Kernel pass) {
        renderer.pushDebugGroup(pass.label);
        try {
            for (int i = 0; i < pass.textures.length; i++) {
                Surface surface = bindings.get(pass.textures[i]);
                if (surface == null) {
                    throw new IllegalStateException("Missing " + pass.label + " input " + pass.textures[i]);
                }
                renderer.setTexture(i, pass.linear[i] ? surface.linear : surface.point);
            }
            for (int i = 0; i < pass.images.length; i++) {
                String name = pass.images[i];
                if (name.startsWith("rw_spd_mip")) {
                    renderer.setTextureImage(i, mips[name.charAt(name.length() - 1) - '0']);
                } else {
                    Surface target = bindings.get(name);
                    if (target == null || target.storage == null) {
                        throw new IllegalStateException("Missing " + pass.label + " output " + name);
                    }
                    renderer.setTextureImage(i, target.storage);
                }
            }
            renderer.prepareShader(pass.shader);
            renderer.dispatchCompute(pass.groupsX, pass.groupsY, 1);
            renderer.resourceBarrier(RGIBarrier.STORAGE_IMAGE | RGIBarrier.SAMPLED_TEXTURE);
        } catch (TextureUnitException failure) {
            throw new IllegalStateException("Cannot bind " + pass.label, failure);
        } finally {
            renderer.popDebugGroup();
        }
    }

    private static void checkSize(Texture2D texture, int width, int height) {
        Image image = texture.getImage();
        if (image.getMultiSamples() > 1 || image.getWidth() != width || image.getHeight() != height) {
            throw new IllegalArgumentException("FSR3 expects single-sample inputs at render resolution");
        }
    }

    @Override
    public Texture2D reconstruct(RenderManager manager, Texture2D color, Texture2D depth,
            Texture2D motion, Texture2D reactive, Texture2D composition, Camera camera,
            Vector2f jitterPixels, float deltaSeconds, int outputWidth, int outputHeight,
            float sharpness, boolean reset) {
        Renderer active = manager.getRenderer();
        if (!supports(active) || renderer != null && renderer != active) {
            throw new UnsupportedOperationException("FSR3 requires its owning Vulkan renderer");
        }
        int width = color.getImage().getWidth();
        int height = color.getImage().getHeight();
        if (width < 1 || height < 1 || outputWidth < width || outputHeight < height
                || camera.isParallelProjection()) {
            throw new IllegalArgumentException("FSR3 requires perspective and output >= render size");
        }
        checkSize(color, width, height);
        checkSize(depth, width, height);
        checkSize(motion, width, height);
        if (reactive != null) {
            checkSize(reactive, width, height);
        }
        if (composition != null) {
            checkSize(composition, width, height);
        }
        if (renderer == null || rw != width || rh != height || ow != outputWidth || oh != outputHeight) {
            close();
            renderer = (RGIRenderer) active;
            adapter = (VulkanLegacyAdapter) renderer.getRGI();
            rw = width;
            rh = height;
            ow = outputWidth;
            oh = outputHeight;
            try {
                allocate();
            } catch (IOException failure) {
                close();
                throw new IllegalStateException("Cannot load FSR3 resources", failure);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
            reset = true;
        }
        if (reset) {
            frame = 0;
            previousX = jitterPixels.x;
            previousY = jitterPixels.y;
            clear("frame_info", -1, 1);
            clear("spd_mips", 0, 0);
            clear("spd_global_atomic", 0, 0);
            clear("new_locks", 0, 0);
            clear("accumulation1", 0, 0);
            clear("luma1", 0, 0);
            clear("luma_history1", 0, 0);
            clear("internal_upscaled_color1", 0, 0);
        }
        clear("reconstructed_previous_nearest_depth", 1, 0);
        input("r_input_color_jittered", color);
        input("r_input_depth", depth);
        input("r_input_motion_vectors", motion);
        input("r_reactive_mask", reactive);
        input("r_transparency_and_composition_mask", composition);
        boolean even = (frame & 1) == 0;
        history("accumulation", even);
        history("internal_upscaled_color", even);
        history("luma_history", even);
        bindings.put("r_rcas_input", bindings.get("rw_internal_upscaled_color"));
        Surface currentLuma = owned.get(even ? "luma0" : "luma1");
        bindings.put("rw_current_luma", currentLuma);
        bindings.put("r_current_luma", currentLuma);
        bindings.put("r_previous_luma", owned.get(even ? "luma1" : "luma0"));
        updateConstants(camera, jitterPixels, deltaSeconds, sharpness);
        for (Kernel pass : passes) {
            dispatch(pass);
        }
        previousX = jitterPixels.x;
        previousY = jitterPixels.y;
        frame++;
        return owned.get("upscaled_output").linear;
    }

    @Override
    public void close() {
        if (renderer == null) {
            return;
        }
        for (Kernel pass : passes) {
            renderer.deleteShader(pass.shader);
        }
        passes.clear();
        for (Surface surface : owned.values()) {
            renderer.deleteImage(surface.point.getImage());
        }
        owned.clear();
        inputs.clear();
        bindings.clear();
        java.util.Arrays.fill(mips, null);
        for (int i = 0; i < constants.length; i++) {
            if (constants[i] != null) {
                renderer.deleteBuffer(constants[i]);
                constants[i] = null;
            }
        }
        renderer = null;
        adapter = null;
    }
}
