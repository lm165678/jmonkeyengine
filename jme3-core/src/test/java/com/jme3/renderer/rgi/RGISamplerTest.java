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

import com.jme3.renderer.rgi.RGIShaderBindings.BufferBinding;
import com.jme3.renderer.rgi.RGIShaderBindings.Descriptor;
import com.jme3.renderer.rgi.RGIShaderBindings.SampledTextureBinding;
import com.jme3.renderer.rgi.RGIShaderBindings.Value;
import com.jme3.shader.VarType;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RGISamplerTest {
    private final RGIShaderProgram program = new RGIShaderProgram() { };
    private final RGITexture texture = new RGITexture() { };
    private final RGISampler sampler = new RGISampler() { };

    @Test
    void defaultsRemainNearestClampAndNullIsNeverAnImplicitDefault() {
        RGISampler.Descriptor defaults = new RGISampler.Descriptor();
        assertEquals(RGISampler.Filter.NEAREST, defaults.minFilter);
        assertEquals(RGISampler.Filter.NEAREST, defaults.magFilter);
        assertEquals(RGISampler.Wrap.CLAMP_TO_EDGE, defaults.wrapU);
        assertEquals(RGISampler.Wrap.CLAMP_TO_EDGE, defaults.wrapV);
        assertThrows(IllegalArgumentException.class, () -> new RGISampler.Descriptor(null,
                defaults.magFilter, defaults.wrapU, defaults.wrapV));
        assertThrows(IllegalArgumentException.class, () -> new RGISampler.Descriptor(defaults.minFilter,
                null, defaults.wrapU, defaults.wrapV));
        assertThrows(IllegalArgumentException.class, () -> new RGISampler.Descriptor(defaults.minFilter,
                defaults.magFilter, null, defaults.wrapV));
        assertThrows(IllegalArgumentException.class, () -> new RGISampler.Descriptor(defaults.minFilter,
                defaults.magFilter, defaults.wrapU, null));
    }

    @Test
    void copiedAssociationArraysKeepImmutableTextureAndSamplerIdentity() {
        SampledTextureBinding original = new SampledTextureBinding("u_Texture", texture, sampler);
        SampledTextureBinding[] values = {original};
        Descriptor captured = descriptor(new Value[0], values);
        values[0] = null;
        captured.RGISampledTextures()[0] = null;
        assertSame(original, captured.RGISampledTextures()[0]);
        assertSame(texture, captured.RGISampledTextures()[0].texture);
        assertSame(sampler, captured.RGISampledTextures()[0].sampler);
        assertEquals("u_Texture", captured.RGISampledTextures()[0].name);
    }

    @Test
    void validatesNamesAndRejectsDuplicateTypedOrLegacyUniformNames() {
        for (String invalid : new String[]{null, "", "  ", "image\0alias"}) {
            assertThrows(IllegalArgumentException.class, () -> new SampledTextureBinding(invalid, texture, sampler));
        }
        assertThrows(IllegalArgumentException.class, () -> new SampledTextureBinding("image", null, sampler));
        assertThrows(IllegalArgumentException.class, () -> new SampledTextureBinding("image", texture, null));
        SampledTextureBinding image = new SampledTextureBinding("image", texture, sampler);
        assertThrows(IllegalArgumentException.class, () -> descriptor(new Value[0], image, image));
        assertThrows(IllegalArgumentException.class, () -> descriptor(new Value[0], image, null));
        assertThrows(IllegalArgumentException.class,
                () -> descriptor(new Value[]{new Value("image", VarType.Texture2D, texture)}, image));
        assertThrows(IllegalArgumentException.class,
                () -> descriptor(new Value[]{new Value("image", VarType.Int, 0)}, image));
        assertEquals(2, descriptor(new Value[0], image,
                new SampledTextureBinding("other", texture, sampler)).RGISampledTextures().length);
    }

    @Test
    void oldConstructorsRemainUnambiguousWithoutIndependentSamplerBindings() {
        assertEquals(0, new Descriptor(program).RGISampledTextures().length);
        assertEquals(0, new Descriptor(program, new Value[0], new BufferBinding[0]).RGISampledTextures().length);
        assertThrows(IllegalArgumentException.class, () -> new Descriptor(program, (Value[]) null));
        assertThrows(IllegalArgumentException.class,
                () -> new Descriptor(program, new Value[0], new BufferBinding[0], null));
    }

    private Descriptor descriptor(Value[] values, SampledTextureBinding... sampled) {
        return new Descriptor(program, values, new BufferBinding[0], sampled);
    }
}
