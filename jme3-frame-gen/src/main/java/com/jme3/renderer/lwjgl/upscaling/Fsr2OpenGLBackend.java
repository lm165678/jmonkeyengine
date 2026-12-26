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
import com.jme3.renderer.*;
import com.jme3.texture.*;
import com.jme3.util.BufferUtils;
import org.lwjgl.opengl.*;
import java.io.*;
import java.nio.*;
import java.util.*;

/** OpenGL adapter for AMD FSR2's FP32 compute pipeline. */
public final class Fsr2OpenGLBackend extends Fsr2Pipeline<Fsr2OpenGLBackend.Surface> {
    private final Map<String, Integer> programs = new LinkedHashMap<>();
    private final Map<String, List<Binding>> uniformBindings = new HashMap<>();
    private final int[] buffers = new int[3];
    private final int[] samplers = new int[2];
    private int framebuffer;
    private Texture2D result;
    private Texture2D alternate;
    private Renderer lastRenderer;

    static final class Surface {
        int texture, format, levels;
        Surface(int texture, int format, int levels) {
            this.texture = texture;
            this.format = format;
            this.levels = levels;
        }
    }

    private static final class Binding {
        String name;
        int unit;
        boolean image;
        boolean linear;
    }

    private void inspectBindings(String name, int program) {
        GL20.glUseProgram(program);
        String[] blocks = {"cbFSR2_t", "cbSPD_t", "cbRCAS_t"};
        for (int i = 0; i < blocks.length; i++) {
            int block = GL31.glGetUniformBlockIndex(program, blocks[i]);
            if (block != GL31.GL_INVALID_INDEX) {
                GL31.glUniformBlockBinding(program, block, i);
            }
        }
        List<Binding> layout = new ArrayList<>();
        IntBuffer size = BufferUtils.createIntBuffer(1);
        IntBuffer type = BufferUtils.createIntBuffer(1);
        int textures = 0;
        int images = 0;
        for (int i = 0; i < GL20.glGetProgrami(program, GL20.GL_ACTIVE_UNIFORMS); i++) {
            String uniform = GL20.glGetActiveUniform(program, i, 256, size, type);
            int location = GL20.glGetUniformLocation(program, uniform);
            if (location < 0) {
                continue;
            }
            Binding binding = new Binding();
            binding.linear = uniform.endsWith("_linear");
            binding.name = binding.linear ? uniform.substring(0, uniform.length() - 7) : uniform;
            binding.image = type.get(0) == GL42.GL_IMAGE_2D || type.get(0) == GL42.GL_UNSIGNED_INT_IMAGE_2D;
            if (!binding.image && type.get(0) != GL20.GL_SAMPLER_2D
                    && type.get(0) != GL30.GL_UNSIGNED_INT_SAMPLER_2D) {
                throw new IllegalStateException("Unexpected FSR2 uniform " + uniform);
            }
            binding.unit = binding.image ? images++ : textures++;
            GL20.glUniform1i(location, binding.unit);
            layout.add(binding);
        }
        if (textures > GL11.glGetInteger(GL43.GL_MAX_COMPUTE_TEXTURE_IMAGE_UNITS)
                || images > GL11.glGetInteger(GL42.GL_MAX_IMAGE_UNITS)) {
            throw new UnsupportedOperationException("Insufficient FSR2 texture/image binding slots");
        }
        uniformBindings.put(name, layout);
    }

    @Override
    public boolean supports(Renderer renderer) {
        return renderer instanceof com.jme3.renderer.opengl.GLRenderer
                && renderer.getCaps().contains(Caps.OpenGL43);
    }

    private int compile(String pass) {
        String source = shaderSource(pass);
        int shader = GL20.glCreateShader(GL43.GL_COMPUTE_SHADER);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == 0) {
            String log = GL20.glGetShaderInfoLog(shader);
            GL20.glDeleteShader(shader);
            throw new IllegalStateException("FSR2 " + pass + ": " + log);
        }
        int program = GL20.glCreateProgram();
        GL20.glAttachShader(program, shader);
        GL20.glLinkProgram(program);
        GL20.glDeleteShader(shader);
        if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == 0) {
            String log = GL20.glGetProgramInfoLog(program);
            GL20.glDeleteProgram(program);
            throw new IllegalStateException("FSR2 link " + pass + ": " + log);
        }
        return program;
    }

    private Surface surface(String name, int width, int height, int format, int levels) {
        int id = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
        GL42.glTexStorage2D(GL11.GL_TEXTURE_2D, levels, format, Math.max(1, width), Math.max(1, height));
        Surface surface = new Surface(id, format, levels);
        surfaces.put(name, surface);
        clear(surface, 0, width, height);
        return surface;
    }

    private void clear(Surface surface, float value, int width, int height) {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        for (int level = 0; level < surface.levels; level++) {
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, surface.texture, level);
            if (surface.format == GL30.GL_R32UI) {
                GL30.glClearBufferuiv(GL11.GL_COLOR, 0, new int[]{Float.floatToRawIntBits(value), 0, 0, 0});
            } else {
                GL30.glClearBufferfv(GL11.GL_COLOR, 0, new float[]{value, value, value, value});
            }
        }
    }

    private void allocate(int width, int height, int outputWidth, int outputHeight) {
        close();
        rw = width;
        rh = height;
        ow = outputWidth;
        oh = outputHeight;
        framebuffer = GL30.glGenFramebuffers();
        for (String pass : activePasses()) {
            int program = compile(pass);
            programs.put(pass, program);
            inspectBindings(pass, program);
        }
        for (int i = 0; i < buffers.length; i++) {
            buffers[i] = GL15.glGenBuffers();
        }
        for (int i = 0; i < 2; i++) {
            samplers[i] = GL33.glGenSamplers();
            GL33.glSamplerParameteri(samplers[i], GL11.GL_TEXTURE_MIN_FILTER, i == 0 ? GL11.GL_NEAREST : GL11.GL_LINEAR_MIPMAP_NEAREST);
            GL33.glSamplerParameteri(samplers[i], GL11.GL_TEXTURE_MAG_FILTER, i == 0 ? GL11.GL_NEAREST : GL11.GL_LINEAR);
            GL33.glSamplerParameteri(samplers[i], GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL33.glSamplerParameteri(samplers[i], GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        }
        surface("reconstructed_previous_nearest_depth", rw, rh, GL30.GL_R32UI, 1);
        surface("prepared_input_color", rw, rh, GL30.GL_RGBA16F, 1);
        surface("dilatedDepth", rw, rh, GL30.GL_R32F, 1);
        surface("lock_input_luma", rw, rh, GL30.GL_R16F, 1);
        surface("dilated_reactive_masks", rw, rh, GL30.GL_RG8, 1);
        surface("new_locks", ow, oh, GL30.GL_R8, 1);
        for (int i = 0; i < 2; i++) {
            surface("motion" + i, rw, rh, GL30.GL_RG16F, 1);
            surface("lock" + i, ow, oh, GL30.GL_RG16F, 1);
            surface("internal" + i, ow, oh, GL30.GL_RGBA16F, 1);
            surface("luma" + i, ow, oh, GL11.GL_RGBA8, 1);
        }
        int mips = Math.max(1, 32 - Integer.numberOfLeadingZeros(Math.max(rw / 2, rh / 2)));
        surface("imgMips", Math.max(1, rw / 2), Math.max(1, rh / 2), GL30.GL_R16F, mips);
        surface("spd_global_atomic", 1, 1, GL30.GL_R32UI, 1);
        surface("auto_exposure", 1, 1, GL30.GL_RG32F, 1);
        surface("input_exposure", 1, 1, GL30.GL_RG32F, 1);
        clear(surfaces.get("input_exposure"), 1, 1, 1);
        surface("zero", rw, rh, GL30.GL_R8, 1);
        if (sharpensOnOutput()) {
            result = view(surfaces.get("internal0"));
            alternate = view(surfaces.get("internal1"));
        } else {
            result = view(surface("upscaled_output", ow, oh, GL30.GL_RGBA16F, 1));
        }
        clear(surfaces.get("reconstructed_previous_nearest_depth"), 1, rw, rh);
        createLuts();
    }

    private Texture2D view(Surface output) {
        Image image = new Image(Image.Format.RGBA16F, ow, oh, (ByteBuffer) null);
        image.setId(output.texture);
        image.clearUpdateNeeded();
        Texture2D view = new Texture2D(image);
        view.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        view.setMagFilter(Texture.MagFilter.Bilinear);
        return view;
    }

    private void createLuts() {
        Surface lut = surface("lanczos_lut", 128, 1, GL31.GL_R16_SNORM, 1);
        ShortBuffer weights = BufferUtils.createShortBuffer(128);
        for (int i = 0; i < 128; i++) {
            double x = 2.0 * i / 127;
            double weight = x == 0 ? 1 : Math.sin(Math.PI * x) * Math.sin(Math.PI * x / 2) / (Math.PI * Math.PI * x * x / 2);
            weights.put((short) Math.round(weight * 32767));
        }
        weights.flip();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, lut.texture);
        GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 128, 1, GL11.GL_RED, GL11.GL_SHORT, weights);
        // The maximum-bias table is supplied as a signed-normalized AMD resource.
        Surface bias = surface("upsample_maximum_bias_lut", 16, 16, GL31.GL_R16_SNORM, 1);
        try (InputStream stream = getClass().getResourceAsStream(ROOT + "maximum_bias.bin")) {
            if (stream == null) {
                throw new FileNotFoundException("maximum_bias.bin");
            }
            byte[] bytes = stream.readAllBytes();
            ByteBuffer data = BufferUtils.createByteBuffer(bytes.length);
            data.put(bytes).flip();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, bias.texture);
            GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 16, 16, GL11.GL_RED, GL11.GL_SHORT, data);
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @Override
    protected void constants(int index, ByteBuffer data) {
        data.flip();
        GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, buffers[index]);
        GL15.glBufferData(GL31.GL_UNIFORM_BUFFER, data, GL15.GL_DYNAMIC_DRAW);
        GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, index, buffers[index]);
    }

    @Override
    protected void bindExternal(Renderer renderer, String name, Texture2D texture) {
        try {
            renderer.setTexture(0, texture);
        } catch (com.jme3.renderer.TextureUnitException exception) {
            throw new IllegalStateException("Cannot upload FSR2 input", exception);
        }
        map(name, new Surface(texture.getImage().getId(), 0, 1));
    }

    @Override
    protected void dispatch(String name, int x, int y) {
        int program = programs.get(name);
        GL20.glUseProgram(program);
        for (Binding binding : uniformBindings.get(name)) {
            Surface surface = bindings.get(binding.name);
            if (surface == null) {
                throw new IllegalStateException("Unbound FSR2 resource " + name + "/" + binding.name);
            }
            if (!binding.image) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + binding.unit);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, surface.texture);
                GL33.glBindSampler(binding.unit, samplers[binding.linear ? 1 : 0]);
            } else {
                int mip = binding.name.equals("rw_img_mip_shading_change") ? 4 : binding.name.equals("rw_img_mip_5") ? 5 : 0;
                GL42.glBindImageTexture(binding.unit, surface.texture, Math.min(mip, surface.levels - 1),
                        false, 0, GL15.GL_READ_WRITE, surface.format);
            }
        }
        GL43.glDispatchCompute(x, y, 1);
        GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
    }

    @Override
    protected void beforeDispatch() {
        // SPD resets its counter in the last participating workgroup.
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
    }

    @Override
    public Texture2D reconstruct(RenderManager manager, Texture2D color, Texture2D depth,
            Texture2D motion, Texture2D reactive, Texture2D composition, Camera camera,
            Vector2f jitterPixels, float deltaSeconds, int outputWidth, int outputHeight,
            float sharpness, boolean reset) {
        Renderer renderer = manager.getRenderer();
        if (!supports(renderer)) {
            throw new UnsupportedOperationException("The FSR2 OpenGL provider requires an OpenGL 4.3 renderer");
        }
        lastRenderer = renderer;
        int width = color.getImage().getWidth();
        int height = color.getImage().getHeight();
        validateInputs(color, depth, motion, reactive, composition, camera, outputWidth, outputHeight);
        int oldFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        try {
            renderer.invalidateState();
            if (rw != width || rh != height || ow != outputWidth || oh != outputHeight || programs.isEmpty()) {
                allocate(width, height, outputWidth, outputHeight);
                reset = true;
            }
            if (reset) {
                frame = 0;
                for (Map.Entry<String, Surface> item : surfaces.entrySet()) {
                    if (item.getKey().startsWith("lock") || item.getKey().startsWith("internal") || item.getKey().startsWith("luma")) {
                        clear(item.getValue(), 0, ow, oh);
                    }
                }
                clear(surfaces.get("imgMips"), 0, rw / 2, rh / 2);
                clear(surfaces.get("new_locks"), 0, ow, oh);
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
                GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                        GL11.GL_TEXTURE_2D, surfaces.get("auto_exposure").texture, 0);
                GL30.glClearBufferfv(GL11.GL_COLOR, 0, new float[]{-1, 1e8f, 0, 0});
                clear(surfaces.get("reconstructed_previous_nearest_depth"), 1, rw, rh);
            }
            execute(renderer, color, depth, motion, reactive, composition, camera,
                    jitterPixels, deltaSeconds, sharpness);
            // execute increments frame after writing the current history slot.
            return alternate != null && (frame & 1) == 0 ? alternate : result;
        } finally {
            for (int i = 0; i < 32; i++) {
                GL33.glBindSampler(i, 0);
            }
            GL20.glUseProgram(0);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, oldFramebuffer);
            renderer.invalidateState();
        }
    }

    @Override
    public void close() {
        for (int program : programs.values()) {
            GL20.glDeleteProgram(program);
        }
        programs.clear();
        uniformBindings.clear();
        for (Surface surface : surfaces.values()) {
            GL11.glDeleteTextures(surface.texture);
        }
        surfaces.clear();
        bindings.clear();
        for (int i = 0; i < buffers.length; i++) {
            if (buffers[i] != 0) {
                GL15.glDeleteBuffers(buffers[i]);
                buffers[i] = 0;
            }
        }
        for (int i = 0; i < samplers.length; i++) {
            if (samplers[i] != 0) {
                GL33.glDeleteSamplers(samplers[i]);
                samplers[i] = 0;
            }
        }
        if (framebuffer != 0) {
            GL30.glDeleteFramebuffers(framebuffer);
            framebuffer = 0;
        }
        if (result != null) {
            result.getImage().resetObject();
            result = null;
        }
        if (alternate != null) {
            alternate.getImage().resetObject();
            alternate = null;
        }
        if (lastRenderer != null) {
            lastRenderer.invalidateState();
        }
    }
}
