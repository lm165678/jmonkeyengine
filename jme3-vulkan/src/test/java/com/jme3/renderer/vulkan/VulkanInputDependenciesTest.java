/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.util.ChangeTracker;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanInputDependenciesTest {
    @Test
    void materialPublicationDoesNotRequireRevalidatingUnchangedVertexInputs() {
        var buffer = new com.jme3.scene.shape.Box(1, 1, 1).getBuffer(com.jme3.scene.VertexBuffer.Type.Position);
        ChangeTracker material = new ChangeTracker();
        try (VulkanInputDependencies inputs = new VulkanInputDependencies()) {
            inputs.addResource(buffer);
            inputs.addInput(material);
            long draw = inputs.version();
            long vertices = inputs.resourceVersion();
            material.invalidate();
            assertFalse(inputs.isCurrent(draw));
            assertTrue(inputs.areResourcesCurrent(vertices));
            inputs.version();
            assertTrue(inputs.areResourcesCurrent(vertices));
            buffer.setUpdateNeeded();
            assertFalse(inputs.areResourcesCurrent(vertices));
            inputs.version();
            assertFalse(inputs.areResourcesCurrent(vertices));
        }
    }

    @Test
    void meshAndThreeMaterialChangesShareOneDrawInvalidation() {
        var geometry = new com.jme3.scene.Geometry("draw", new com.jme3.scene.shape.Box(1, 1, 1));
        var positions = geometry.getMesh().getBuffer(com.jme3.scene.VertexBuffer.Type.Position);
        var color = new com.jme3.material.MatParam(com.jme3.shader.VarType.Vector4,
                "Color", com.jme3.math.ColorRGBA.Red.clone());
        var roughness = new com.jme3.material.MatParam(com.jme3.shader.VarType.Float, "Roughness", .5f);
        var metallic = new com.jme3.material.MatParam(com.jme3.shader.VarType.Float, "Metallic", 0f);
        try (VulkanInputDependencies draw = new VulkanInputDependencies()) {
            draw.addResource(positions);
            draw.addInput(color.getChangeTracker());
            draw.addInput(roughness.getChangeTracker());
            draw.addInput(metallic.getChangeTracker());
            long captured = draw.version();
            positions.setUpdateNeeded();
            color.setValue(com.jme3.math.ColorRGBA.Blue.clone());
            roughness.setValue(.8f);
            metallic.setValue(.2f);
            assertFalse(draw.isCurrent(captured));
            long rebuilt = draw.version();
            assertEquals(captured + 1, rebuilt);
            assertTrue(draw.isCurrent(rebuilt));
            positions.setUpdateNeeded();
            assertFalse(draw.isCurrent(rebuilt));
        }
    }

    @Test
    void threeEditsInvalidateOnceUntilTheNextConsumption() {
        ChangeTracker color = new ChangeTracker();
        ChangeTracker roughness = new ChangeTracker();
        ChangeTracker texture = new ChangeTracker();
        try (VulkanInputDependencies inputs = new VulkanInputDependencies()) {
            inputs.addInput(color);
            inputs.addInput(roughness);
            inputs.addInput(texture);
            long first = inputs.version();
            color.invalidate();
            roughness.invalidate();
            texture.invalidate();
            assertFalse(inputs.isCurrent(first));
            long next = inputs.version();
            assertEquals(first + 1, next);
            assertTrue(inputs.isCurrent(next));
            // Same frame, but after a draw: the next draw must not reuse old data.
            color.invalidate();
            assertFalse(inputs.isCurrent(next));
            assertEquals(next + 1, inputs.version());
        }
    }

    @Test
    void detachedInputsDoNotChangeClosedRecords() {
        ChangeTracker source = new ChangeTracker();
        VulkanInputDependencies inputs = new VulkanInputDependencies();
        inputs.addInput(source);
        long version = inputs.version();
        inputs.close();
        source.invalidate();
        assertEquals(version, inputs.version());
        assertFalse(inputs.isCurrent(version));
    }
}
