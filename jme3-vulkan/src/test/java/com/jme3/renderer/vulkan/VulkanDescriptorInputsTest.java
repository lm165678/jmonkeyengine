/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.renderer.rgi.RGIBuffer;
import com.jme3.renderer.rgi.RGISampler;
import com.jme3.renderer.rgi.RGITexture;
import com.jme3.renderer.rgi.RGIShaderBindings.BufferBinding;
import com.jme3.renderer.rgi.RGIShaderBindings.SampledTextureBinding;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanDescriptorInputsTest {
    @Test
    void matrixOnlyObjectsShareDescriptorInputsAcrossOwners() {
        assertTrue(VulkanDescriptorKey.sameInputs(new BufferBinding[0], new SampledTextureBinding[0],
                new BufferBinding[0], new SampledTextureBinding[0]));
        assertFalse(VulkanDescriptorKey.sameInputs(null, null, new BufferBinding[0], new SampledTextureBinding[0]));
    }

    @Test
    void equivalentWrappersReuseInputsButTextureSamplerAndNameChangesDoNot() {
        RGITexture texture = new RGITexture() {};
        RGISampler sampler = new RGISampler() {};
        SampledTextureBinding[] original = {new SampledTextureBinding("color", texture, sampler)};
        SampledTextureBinding[] same = {new SampledTextureBinding(new String("color"), texture, sampler)};
        BufferBinding[] blocks = new BufferBinding[0];
        assertTrue(VulkanDescriptorKey.sameInputs(blocks, original, blocks, same));
        assertFalse(VulkanDescriptorKey.sameInputs(blocks, original, blocks,
                new SampledTextureBinding[]{new SampledTextureBinding("color", new RGITexture() {}, sampler)}));
        assertFalse(VulkanDescriptorKey.sameInputs(blocks, original, blocks,
                new SampledTextureBinding[]{new SampledTextureBinding("color", texture, new RGISampler() {})}));
        assertFalse(VulkanDescriptorKey.sameInputs(blocks, original, blocks,
                new SampledTextureBinding[]{new SampledTextureBinding("normal", texture, sampler)}));
        assertFalse(VulkanDescriptorKey.sameInputs(blocks, original, blocks, new SampledTextureBinding[0]));
    }

    @Test
    void rangesKindsSlotsAndResourceIdentityRemainPartOfTheBinding() {
        RGIBuffer buffer = new RGIBuffer() {};
        BufferBinding[] original = {new BufferBinding(BufferBinding.Kind.UNIFORM, "values", 0, buffer, 0, 64)};
        SampledTextureBinding[] samples = new SampledTextureBinding[0];
        assertTrue(VulkanDescriptorKey.sameInputs(original, samples,
                new BufferBinding[]{new BufferBinding(BufferBinding.Kind.UNIFORM, "values", 0, buffer, 0, 64)}, samples));
        BufferBinding[] replacements = {
            new BufferBinding(BufferBinding.Kind.STORAGE, "values", 0, buffer, 0, 64),
            new BufferBinding(BufferBinding.Kind.UNIFORM, "other", 0, buffer, 0, 64),
            new BufferBinding(BufferBinding.Kind.UNIFORM, "values", 1, buffer, 0, 64),
            new BufferBinding(BufferBinding.Kind.UNIFORM, "values", 0, new RGIBuffer() {}, 0, 64),
            new BufferBinding(BufferBinding.Kind.UNIFORM, "values", 0, buffer, 16, 64),
            new BufferBinding(BufferBinding.Kind.UNIFORM, "values", 0, buffer, 0, 32)
        };
        for (BufferBinding replacement : replacements) {
            assertFalse(VulkanDescriptorKey.sameInputs(original, samples, new BufferBinding[]{replacement}, samples));
        }
    }
}
