/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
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
package com.jme3.renderer.vulkan;

import com.jme3.math.Vector2f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.TextureUnitException;
import com.jme3.renderer.lwjgl.upscaling.Fsr2Pipeline;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.shader.Shader;
import com.jme3.shader.ShaderBufferBlock;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureImage;
import com.jme3.util.BufferUtils;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Native Vulkan FSR2 provider for the direct renderer. The ordinary UpscalingPass
 * selects it through the SPI when storage images and FP filtering are available.
 * A recording route without native resource access is not eligible. Runtime
 * selection, reset and teardown are shown in {@link Fsr2Pipeline}.
 */
public final class Fsr2VulkanBackend extends Fsr2Pipeline<Fsr2VulkanBackend.Surface> {
    private static final String[] BLOCKS = {"cbFSR2_t", "cbSPD_t", "cbRCAS_t"};
    private final BufferObject[] buffers = new BufferObject[BLOCKS.length];
    private final Map<String, Kernel> kernels = new LinkedHashMap<>();
    private final Map<String, Surface> external = new LinkedHashMap<>();
    private TextureImage shadingMip;
    private TextureImage tailMip;
    private RGIRenderer renderer;
    private VulkanLegacyAdapter adapter;

    /** Sampler views share the same Image. Never mutate caller-owned filters. */
    static final class Surface {
        final Texture2D point;
        final Texture2D linear;
        final TextureImage storage;

        Surface(Image image, boolean mipmapped, boolean writable) {
            point = new Texture2D(image);
            point.setMinFilter(mipmapped ? Texture.MinFilter.NearestNearestMipMap : Texture.MinFilter.NearestNoMipMaps);
            point.setMagFilter(Texture.MagFilter.Nearest);
            point.setWrap(Texture.WrapMode.EdgeClamp);
            point.setAnisotropicFilter(1);
            linear = new Texture2D(image);
            linear.setMinFilter(mipmapped ? Texture.MinFilter.BilinearNearestMipMap : Texture.MinFilter.BilinearNoMipMaps);
            linear.setMagFilter(Texture.MagFilter.Bilinear);
            linear.setWrap(Texture.WrapMode.EdgeClamp);
            linear.setAnisotropicFilter(1);
            storage = writable ? new TextureImage(point) : null;
        }
    }

    private static final class Kernel {
        final Shader shader = new Shader();
        String[] textures;
        boolean[] linear;
        String[] images;
    }

    @Override
    public boolean supports(Renderer candidate) {
        return candidate instanceof RGIRenderer
                && ((RGIRenderer) candidate).getRGI() instanceof VulkanLegacyAdapter
                && ((VulkanLegacyAdapter) ((RGIRenderer) candidate).getRGI()).supportsTemporalReconstruction()
                && candidate.getCaps().contains(Caps.FloatTextureFilter)
                && candidate.getCaps().contains(Caps.HalfFloatTextureFilter);
    }

    private void surface(String name, int width, int height, Image.Format format) {
        Image image = new Image(format, width, height, (ByteBuffer) null);
        Surface surface = new Surface(image, "imgMips".equals(name), true);
        surfaces.put(name, surface);
        adapter.clearStorageImage(surface.point, 0f, 0f);
    }

    private void allocate() {
        for (int i = 0; i < buffers.length; i++) {
            buffers[i] = new BufferObject();
        }
        for (String pass : activePasses()) {
            Kernel kernel = new Kernel();
            kernels.put(pass, kernel);
            // JME has no normalized two-channel attachment. The extra channels
            // are never consumed. Keep the existing 8-bit UNORM quantization.
            String source = shaderSource(pass).replace("#version 430\n", "")
                    .replaceAll("\\b((?:rw?_\\w+|cbFSR2_t|cbSPD_t|cbRCAS_t))\\b", "m_$1")
                    .replace("layout(rg8)", "layout(rgba8)").replace("layout(r8)", "layout(rgba8)");
            Shader shader = kernel.shader;
            // Use AMD's workgroup reduction on the baseline SPIR-V 1.0 compiler.
            shader.addSource(Shader.ShaderType.Compute, "FSR2/" + pass, source,
                    "#define SPD_NO_WAVE_OPERATIONS 1\n", "GLSL430");
            List<String> textures = adapter.computeResources(shader, false);
            List<String> images = adapter.computeResources(shader, true);
            kernel.textures = new String[textures.size()];
            kernel.linear = new boolean[textures.size()];
            kernel.images = new String[images.size()];
            for (int i = 0; i < BLOCKS.length; i++) {
                shader.getBufferBlock("m_" + BLOCKS[i]).setBufferObject(ShaderBufferBlock.BufferType.UniformBufferObject, buffers[i]);
            }
            for (int i = 0; i < textures.size(); i++) {
                String name = textures.get(i);
                shader.getUniform(name).setValue(VarType.Int, i);
                kernel.linear[i] = name.endsWith("_linear");
                kernel.textures[i] = name.substring(2, name.length() - (kernel.linear[i] ? 7 : 0));
            }
            for (int i = 0; i < images.size(); i++) {
                String name = images.get(i);
                shader.getUniform(name).setValue(VarType.Int, i);
                kernel.images[i] = name.substring(2);
            }
        }
        surface("reconstructed_previous_nearest_depth", rw, rh, Image.Format.R32UI);
        surface("prepared_input_color", rw, rh, Image.Format.RGBA16F);
        surface("dilatedDepth", rw, rh, Image.Format.R32F);
        surface("lock_input_luma", rw, rh, Image.Format.R16F);
        surface("dilated_reactive_masks", rw, rh, Image.Format.RGBA8);
        surface("new_locks", ow, oh, Image.Format.RGBA8);
        for (int i = 0; i < 2; i++) {
            surface("motion" + i, rw, rh, Image.Format.RG16F);
            surface("lock" + i, ow, oh, Image.Format.RG16F);
            surface("internal" + i, ow, oh, Image.Format.RGBA16F);
            surface("luma" + i, ow, oh, Image.Format.RGBA8);
        }
        surface("imgMips", Math.max(1, rw / 2), Math.max(1, rh / 2), Image.Format.R16F);
        Texture2D pyramid = surfaces.get("imgMips").point;
        int highest = 31 - Integer.numberOfLeadingZeros(Math.max(1, Math.max(rw, rh) / 2));
        shadingMip = new TextureImage(pyramid, Math.min(highest, 4), -1);
        tailMip = new TextureImage(pyramid, Math.min(highest, 5), -1);
        if (Math.max(rw, rh) < 64) {
            // The tiny pyramid has no fifth level. SPD's auxiliary view
            // cannot alias the clamped shading-change level in one dispatch.
            surface("spd_tail", 1, 1, Image.Format.R16F);
        }
        surface("spd_global_atomic", 1, 1, Image.Format.R32UI);
        surface("auto_exposure", 1, 1, Image.Format.RG32F);
        surface("input_exposure", 1, 1, Image.Format.RG32F);
        clear("input_exposure", 1f, 1f);
        surface("zero", rw, rh, Image.Format.RGBA8);
        if (!sharpensOnOutput()) {
            surface("upscaled_output", ow, oh, Image.Format.RGBA16F);
        }
        createLuts();
    }

    private void createLuts() {
        ByteBuffer weights = BufferUtils.createByteBuffer(128 * Float.BYTES);
        for (int i = 0; i < 128; i++) {
            double x = 2.0 * i / 127;
            double weight = x == 0 ? 1 : Math.sin(Math.PI * x) * Math.sin(Math.PI * x / 2) / (Math.PI * Math.PI * x * x / 2);
            weights.putFloat(Math.round(weight * 32767) / 32767f);
        }
        surfaces.put("lanczos_lut", new Surface(new Image(Image.Format.R32F, 128, 1, weights.flip()), false, false));
        try (InputStream stream = getClass().getResourceAsStream(ROOT + "maximum_bias.bin")) {
            if (stream == null) {
                throw new IOException("Missing FSR2 maximum_bias.bin");
            }
            ByteBuffer bytes = ByteBuffer.wrap(stream.readAllBytes()).order(ByteOrder.LITTLE_ENDIAN);
            ByteBuffer bias = BufferUtils.createByteBuffer(16 * 16 * Float.BYTES);
            for (int i = 0; i < 256; i++) {
                bias.putFloat(Math.max(-1f, bytes.getShort() / 32767f));
            }
            surfaces.put("upsample_maximum_bias_lut", new Surface(new Image(Image.Format.R32F, 16, 16, bias.flip()), false, false));
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private void clear(String name, float red, float green) {
        adapter.clearStorageImage(surfaces.get(name).point, red, green);
    }

    @Override
    protected void bindExternal(Renderer renderer, String name, Texture2D texture) {
        // Views are owned by this context. Reuse them even when the caller
        // rotates input images. Neither sampler modifies the caller's texture.
        Surface input = external.get(name);
        Image image = texture.getImage();
        if (input == null) {
            input = new Surface(image, false, false);
            external.put(name, input);
        } else if (input.point.getImage() != image) {
            input.point.setImage(image);
            input.linear.setImage(image);
        }
        map(name, input);
    }

    @Override
    protected void constants(int index, ByteBuffer data) {
        BufferObject block = buffers[index];
        if (block.getDataSize() != data.position()) {
            block.initializeEmpty(data.position());
        }
        block.getData().clear().put(data.flip()).flip();
        block.setUpdateNeeded();
    }

    @Override
    protected void beforeDispatch() {
        if (surfaces.containsKey("spd_tail")) {
            bindings.put("rw_img_mip_5", surfaces.get("spd_tail"));
        }
        // SPD resets its counter in the last participating workgroup.
    }

    @Override
    protected void dispatch(String name, int x, int y) {
        Kernel kernel = kernels.get(name);
        try {
            for (int i = 0; i < kernel.textures.length; i++) {
                String uniform = kernel.textures[i];
                Surface surface = bindings.get(uniform);
                if (surface == null) {
                    throw new IllegalStateException("Unbound FSR2 sampler " + name + "/" + uniform);
                }
                renderer.setTexture(i, kernel.linear[i] ? surface.linear : surface.point);
            }
            for (int i = 0; i < kernel.images.length; i++) {
                String uniform = kernel.images[i];
                Surface surface = bindings.get(uniform);
                if (surface == null || surface.storage == null) {
                    throw new IllegalStateException("Unbound FSR2 image " + name + "/" + uniform);
                }
                TextureImage image = surface.storage;
                if (surface == surfaces.get("imgMips")) {
                    image = uniform.equals("rw_img_mip_shading_change") ? shadingMip : tailMip;
                }
                renderer.setTextureImage(i, image);
            }
        } catch (TextureUnitException error) {
            throw new IllegalStateException("Cannot bind FSR2 pass " + name, error);
        }
        renderer.prepareShader(kernel.shader);
        renderer.dispatchCompute(x, y, 1);
        renderer.resourceBarrier(RGIBarrier.STORAGE_IMAGE | RGIBarrier.SAMPLED_TEXTURE);
    }

    @Override
    public Texture2D reconstruct(RenderManager manager, Texture2D color, Texture2D depth,
            Texture2D motion, Texture2D reactive, Texture2D composition, Camera camera,
            Vector2f jitterPixels, float deltaSeconds, int outputWidth, int outputHeight,
            float sharpness, boolean reset) {
        Renderer active = manager.getRenderer();
        if (!supports(active) || renderer != null && renderer != active) {
            throw new UnsupportedOperationException("FSR2 requires its owning Vulkan renderer");
        }
        validateInputs(color, depth, motion, reactive, composition, camera, outputWidth, outputHeight);
        int width = color.getImage().getWidth();
        int height = color.getImage().getHeight();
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
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
            reset = true;
        }
        if (reset) {
            frame = 0;
            for (String key : surfaces.keySet()) {
                if (key.startsWith("lock") || key.startsWith("internal") || key.startsWith("luma")) {
                    clear(key, 0f, 0f);
                }
            }
            clear("imgMips", 0f, 0f);
            clear("new_locks", 0f, 0f);
            clear("auto_exposure", -1f, 1e8f);
            clear("reconstructed_previous_nearest_depth", 1f, 0f);
        }
        execute(renderer, color, depth, motion, reactive, composition, camera,
                jitterPixels, deltaSeconds, sharpness);
        return sharpensOnOutput() ? bindings.get("r_rcas_input").linear : surfaces.get("upscaled_output").linear;
    }

    @Override
    public void close() {
        if (renderer == null) {
            return;
        }
        for (Kernel kernel : kernels.values()) {
            renderer.deleteShader(kernel.shader);
        }
        kernels.clear();
        for (Surface surface : surfaces.values()) {
            renderer.deleteImage(surface.point.getImage());
        }
        surfaces.clear();
        external.clear();
        shadingMip = null;
        tailMip = null;
        bindings.clear();
        for (int i = 0; i < buffers.length; i++) {
            if (buffers[i] != null) {
                renderer.deleteBuffer(buffers[i]);
                buffers[i] = null;
            }
        }
        renderer = null;
        adapter = null;
    }
}
