/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.material.RenderState;
import com.jme3.renderer.rgi.RGIGraphicsPipeline;
import com.jme3.texture.Image;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanPipelineKeyTest {
    @Test
    void srgbAttachmentViewHasItsOwnPipelineAndRenderPassKey() {
        Image.Format[] formats = {Image.Format.RGBA8};
        VulkanAttachmentLayout linear = new VulkanAttachmentLayout(formats, Image.Format.Depth24);
        VulkanAttachmentLayout encoded = new VulkanAttachmentLayout(formats, Image.Format.Depth24, 1, true);
        assertNotEquals(linear, encoded);
        assertEquals(org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM, linear.attachmentFormat(0));
        assertEquals(org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_SRGB, encoded.attachmentFormat(0));
        RenderState state = new RenderState();
        assertNotEquals(key(state), new VulkanLegacyAdapter.PipelineKey(state, encoded,
                "position-float3", RGIGraphicsPipeline.Topology.TRIANGLES, 0, false));
        assertThrows(IllegalArgumentException.class, () -> new VulkanAttachmentLayout(
                new Image.Format[]{Image.Format.RGBA16F}, null, 1, true));
    }

    private static VulkanLegacyAdapter.PipelineKey key(RenderState state) {
        return new VulkanLegacyAdapter.PipelineKey(state,
                new VulkanAttachmentLayout(new Image.Format[]{Image.Format.RGBA8}, Image.Format.Depth24),
                "position-float3", RGIGraphicsPipeline.Topology.TRIANGLES, 0, false);
    }

    @Test
    void repeatedDrawsReusePipelinesAcrossIndependentEquivalentStates() {
        Map<VulkanLegacyAdapter.PipelineKey, Integer> cache = new HashMap<>();
        cache.put(key(new RenderState()), 42);
        for (int draw = 0; draw < 1000; draw++) {
            assertEquals(42, cache.computeIfAbsent(key(new RenderState()), ignored -> 99));
        }
        assertEquals(1, cache.size());
    }

    @Test
    void keySurvivesMutableCallerAndDistinguishesBlendEquation() {
        RenderState state = new RenderState();
        VulkanLegacyAdapter.PipelineKey first = key(state);
        int hash = first.hashCode();
        assertTrue(first.matchesState(state.clone()));
        state.setBlendMode(RenderState.BlendMode.Alpha);
        assertFalse(first.matchesState(state));
        VulkanLegacyAdapter.PipelineKey alpha = key(state);
        assertNotEquals(first, alpha);
        state.setBlendEquation(RenderState.BlendEquation.Subtract);
        assertFalse(alpha.matchesState(state));
        assertNotEquals(alpha, key(state));
        state = new RenderState();
        state.setLineWidth(3);
        assertFalse(first.matchesState(state));
        state.setLineWidth(1);
        assertTrue(first.matchesState(state));
        assertEquals(hash, first.hashCode());
        assertEquals(first, key(new RenderState()));
    }

    @Test
    void attachmentSamplesAndVertexLayoutRemainPartOfTheKey() {
        RenderState state = new RenderState();
        VulkanAttachmentLayout target = new VulkanAttachmentLayout(new Image.Format[]{Image.Format.RGBA8},
                Image.Format.Depth24, 4);
        assertNotEquals(key(state), new VulkanLegacyAdapter.PipelineKey(state, target,
                "position-float3", RGIGraphicsPipeline.Topology.TRIANGLES, 0, false));
        assertNotEquals(key(state), new VulkanLegacyAdapter.PipelineKey(state,
                new VulkanAttachmentLayout(new Image.Format[]{Image.Format.RGBA8}, Image.Format.Depth24),
                "position-float3/normal-float3", RGIGraphicsPipeline.Topology.TRIANGLES, 0, false));
    }

    @Test
    void patchSizeIsPartOfTheNativePipelineKey() {
        RenderState state = new RenderState();
        VulkanAttachmentLayout target = new VulkanAttachmentLayout(
                new Image.Format[]{Image.Format.RGBA8}, Image.Format.Depth24);
        VulkanLegacyAdapter.PipelineKey triangle = new VulkanLegacyAdapter.PipelineKey(
                state, target, "position", RGIGraphicsPipeline.Topology.PATCHES, 3, false);
        VulkanLegacyAdapter.PipelineKey quad = new VulkanLegacyAdapter.PipelineKey(
                state, target, "position", RGIGraphicsPipeline.Topology.PATCHES, 4, false);
        assertNotEquals(triangle, quad);
        assertEquals(quad, new VulkanLegacyAdapter.PipelineKey(
                state, target, "position", RGIGraphicsPipeline.Topology.PATCHES, 4, false));
    }
}
