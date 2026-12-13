/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.renderer.rgi.RGIShaderBindings.BufferBinding;
import com.jme3.renderer.rgi.RGIShaderBindings.SampledTextureBinding;
import java.util.Arrays;

/** Native descriptor contents plus Java identities prevent native-handle reuse from aliasing old entries. */
final class VulkanDescriptorKey {
    final Object program;
    private final Object[] resources;
    private final long[] contents;
    private final int hash;

    /** Different draw owners can still have identical immutable descriptor inputs. */
    static boolean sameInputs(BufferBinding[] previousBlocks, SampledTextureBinding[] previousSamples,
            BufferBinding[] blocks, SampledTextureBinding[] samples) {
        if (previousBlocks == null || previousSamples == null
                || previousBlocks.length != blocks.length || previousSamples.length != samples.length) {
            return false;
        }
        for (int i = 0; i < blocks.length; i++) {
            BufferBinding a = previousBlocks[i];
            BufferBinding b = blocks[i];
            if (a != b && (a.kind != b.kind || a.buffer != b.buffer || a.bindingPoint != b.bindingPoint
                    || a.byteOffset != b.byteOffset || a.byteSize != b.byteSize || !a.blockName.equals(b.blockName))) {
                return false;
            }
        }
        for (int i = 0; i < samples.length; i++) {
            SampledTextureBinding a = previousSamples[i];
            SampledTextureBinding b = samples[i];
            if (a != b && (a.texture != b.texture || a.sampler != b.sampler || !a.name.equals(b.name))) {
                return false;
            }
        }
        return true;
    }

    // Both arrays are transferred, never reused by the caller.
    VulkanDescriptorKey(Object program, Object[] resources, long[] contents) {
        this.program = program;
        this.resources = resources;
        this.contents = contents;
        int value = System.identityHashCode(program);
        for (Object resource : resources) {
            value = 31 * value + System.identityHashCode(resource);
        }
        hash = 31 * value + Arrays.hashCode(contents);
    }

    @Override
    public int hashCode() {
        return hash;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof VulkanDescriptorKey)) {
            return false;
        }
        VulkanDescriptorKey key = (VulkanDescriptorKey) other;
        if (hash != key.hash || program != key.program || resources.length != key.resources.length
                || !Arrays.equals(contents, key.contents)) {
            return false;
        }
        for (int i = 0; i < resources.length; i++) {
            if (resources[i] != key.resources[i]) {
                return false;
            }
        }
        return true;
    }
}
