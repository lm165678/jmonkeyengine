/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.scene.VertexBuffer;
import com.jme3.scene.Mesh;
import com.jme3.util.BufferUtils;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanVertexSnapshotTest {
    @Test
    void emptyBindPoseBuffersRemainValidUntilTheirLayoutIsInitialized() {
        for (boolean tracked : new boolean[]{false, true}) {
            VertexBuffer empty = new VertexBuffer(VertexBuffer.Type.BindPoseNormal);
            VertexBuffer[] attributes = {positions(), empty};
            assertNull(empty.getFormat());
            try (VulkanVertexSnapshot snapshot = new VulkanVertexSnapshot(attributes, null, null, null, tracked)) {
                assertTrue(snapshot.matches(attributes, null, null, null));
                empty.setupData(VertexBuffer.Usage.CpuOnly, 3, VertexBuffer.Format.Float, BufferUtils.createFloatBuffer(3));
                assertFalse(snapshot.matches(attributes, null, null, null));
            }
        }
    }

    @Test
    void meshOwnedMembershipInvalidatesOnReplacementAndTopologyChanges() {
        Mesh mesh = new Mesh();
        mesh.setBuffer(positions());
        VertexBuffer[] attributes = mesh.getBufferList().getArray();
        try (VulkanVertexSnapshot snapshot = new VulkanVertexSnapshot(attributes, null, null, null, true)) {
            snapshot.observeMesh(mesh, attributes, null);
            assertTrue(snapshot.matches(attributes, null, null, null));
            mesh.clearBuffer(VertexBuffer.Type.Position);
            mesh.setBuffer(positions());
            assertFalse(snapshot.matches(attributes, null, null, null));
            assertFalse(snapshot.matches(mesh.getBufferList().getArray(), null, null, null));
        }
        attributes = mesh.getBufferList().getArray();
        try (VulkanVertexSnapshot snapshot = new VulkanVertexSnapshot(attributes, null, null, null, true)) {
            snapshot.observeMesh(mesh, attributes, null);
            mesh.setMode(Mesh.Mode.Lines);
            assertFalse(snapshot.matches(attributes, null, null, null));
        }
    }

    @Test
    void meshOwnedInputTracksBufferMutationAndUnsubscribesOnClose() {
        Mesh mesh = new Mesh();
        VertexBuffer position = positions();
        mesh.setBuffer(position);
        VertexBuffer[] attributes = mesh.getBufferList().getArray();
        VulkanVertexSnapshot snapshot = new VulkanVertexSnapshot(attributes, null, null, null, true);
        snapshot.observeMesh(mesh, attributes, null);
        assertTrue(snapshot.matches(attributes, null, null, null));
        position.setOffset(4);
        assertFalse(snapshot.matches(attributes, null, null, null));
        snapshot.close();
        snapshot.close();
        mesh.clearBuffer(VertexBuffer.Type.Position);
        assertFalse(snapshot.matches(attributes, null, null, null));
    }

    @Test
    void independentMutableArraysDoNotAcquireMeshFastPath() {
        Mesh mesh = new Mesh();
        mesh.setBuffer(positions());
        VertexBuffer[] independent = mesh.getBufferList().getArray().clone();
        try (VulkanVertexSnapshot snapshot = new VulkanVertexSnapshot(independent, null, null, null, true)) {
            snapshot.observeMesh(mesh, independent, null);
            independent[0] = positions();
            assertFalse(snapshot.matches(independent, null, null, null));
        }
        VertexBuffer[] attributes = mesh.getBufferList().getArray();
        VertexBuffer[] instances = {positions()};
        try (VulkanVertexSnapshot snapshot = new VulkanVertexSnapshot(attributes, instances, null, null, true)) {
            snapshot.observeMesh(mesh, attributes, instances);
            instances[0] = positions();
            assertFalse(snapshot.matches(attributes, instances, null, null));
        }
    }

    private static final class CustomBuffer extends VertexBuffer {
        CustomBuffer() {
            super(Type.Position);
            setupData(Usage.Dynamic, 3, Format.Float,
                    BufferUtils.createFloatBuffer(new float[]{1, 2, 3}));
        }

        void changeLayoutWithoutNotification() {
            offset = 4;
        }
    }
    private static VertexBuffer positions() {
        VertexBuffer value = new VertexBuffer(VertexBuffer.Type.Position);
        value.setupData(VertexBuffer.Usage.Dynamic, 3, VertexBuffer.Format.Float,
                BufferUtils.createFloatBuffer(new float[]{1, 2, 3, 4, 5, 6}));
        return value;
    }

    @Test
    void layoutChangesInvalidateEvenWithoutDataRevisionChanges() {
        VertexBuffer source = positions();
        VertexBuffer[] attributes = {source};
        VulkanVertexSnapshot snapshot = new VulkanVertexSnapshot(attributes, null, null, null);
        long revision = source.getDataRevision();
        assertTrue(snapshot.matches(attributes, null, null, null));
        source.setOffset(4);
        assertEquals(revision, source.getDataRevision());
        assertFalse(snapshot.matches(attributes, null, null, null));
        source.setOffset(0);
        source.setStride(24);
        assertFalse(snapshot.matches(attributes, null, null, null));
        source.setStride(0);
        source.setInstanceSpan(2);
        assertFalse(snapshot.matches(attributes, null, null, null));
        source.setInstanceSpan(0);
        source.setNormalized(true);
        assertFalse(snapshot.matches(attributes, null, null, null));
    }

    @Test
    void mutableArrayMembershipAndStorageRevisionsInvalidate() {
        VertexBuffer source = positions();
        VertexBuffer[] attributes = {source};
        VertexBuffer interleaved = positions();
        VulkanVertexSnapshot snapshot = new VulkanVertexSnapshot(attributes, null, interleaved, null);
        attributes[0] = positions();
        assertFalse(snapshot.matches(attributes, null, interleaved, null));
        attributes[0] = source;
        assertTrue(snapshot.matches(attributes, null, interleaved, null));
        interleaved.setUpdateNeeded();
        assertFalse(snapshot.matches(attributes, null, interleaved, null));
        snapshot = new VulkanVertexSnapshot(attributes, null, interleaved, null);
        source.setUpdateNeeded();
        assertFalse(snapshot.matches(attributes, null, interleaved, null));
    }

    @Test
    void indexOffsetsAndInstanceChangesInvalidate() {
        VertexBuffer indices = new VertexBuffer(VertexBuffer.Type.Index);
        indices.setupData(VertexBuffer.Usage.Static, 1, VertexBuffer.Format.UnsignedShort,
                BufferUtils.createShortBuffer(new short[]{0, 1, 2}));
        VertexBuffer[] attributes = {positions()};
        VertexBuffer[] instances = {positions()};
        VulkanVertexSnapshot snapshot = new VulkanVertexSnapshot(attributes, instances, null, indices);
        indices.setOffset(2);
        assertFalse(snapshot.matches(attributes, instances, null, indices));
        indices.setOffset(0);
        instances[0].setUpdateNeeded();
        assertFalse(snapshot.matches(attributes, instances, null, indices));
        assertFalse(snapshot.matches(attributes, null, null, indices));
    }

    @Test
    void trackedLayoutContentAndDisposalInvalidatePreparedInput() {
        VertexBuffer source = positions();
        VertexBuffer[] attributes = {source};
        Runnable[] changes = {
            () -> source.setOffset(4),
            () -> source.setStride(24),
            () -> source.setNormalized(true),
            () -> source.setInstanced(true),
            () -> source.setInstanceSpan(2),
            () -> source.setInstanced(false),
            source::setUpdateNeeded,
            source::setUpdateNeeded,
            source::dispose
        };
        for (Runnable change : changes) {
            try (VulkanVertexSnapshot snapshot = new VulkanVertexSnapshot(attributes, null, null, null, true)) {
                assertTrue(snapshot.matches(attributes, null, null, null));
                source.clearUpdateNeeded();
                assertTrue(snapshot.matches(attributes, null, null, null));
                change.run();
                assertFalse(snapshot.matches(attributes, null, null, null));
            }
        }
    }

    @Test
    void trackedInputsStillValidateMutableMembershipAndSeparateStreams() {
        VertexBuffer[] attributes = {positions()};
        VertexBuffer[] instances = {positions()};
        VertexBuffer interleaved = positions();
        VertexBuffer indices = positions();
        try (VulkanVertexSnapshot snapshot = new VulkanVertexSnapshot(attributes, instances, interleaved, indices, true)) {
            VertexBuffer saved = attributes[0];
            attributes[0] = positions();
            assertFalse(snapshot.matches(attributes, instances, interleaved, indices));
            attributes[0] = saved;
            assertTrue(snapshot.matches(attributes, instances, interleaved, indices));
            assertFalse(snapshot.matches(attributes, null, interleaved, indices));
            instances[0].setUpdateNeeded();
            assertFalse(snapshot.matches(attributes, instances, interleaved, indices));
        }
        try (VulkanVertexSnapshot snapshot = new VulkanVertexSnapshot(attributes, instances, interleaved, indices, true)) {
            interleaved.setUpdateNeeded();
            assertFalse(snapshot.matches(attributes, instances, interleaved, indices));
        }
        try (VulkanVertexSnapshot snapshot = new VulkanVertexSnapshot(attributes, instances, interleaved, indices, true)) {
            indices.setOffset(4);
            assertFalse(snapshot.matches(attributes, instances, interleaved, indices));
        }
    }

    @Test
    void customBuffersUseConservativeChecksAndCloseInvalidates() {
        CustomBuffer source = new CustomBuffer();
        VertexBuffer[] attributes = {source};
        try (VulkanVertexSnapshot snapshot = new VulkanVertexSnapshot(attributes, null, null, null, true)) {
            assertTrue(snapshot.matches(attributes, null, null, null));
            source.changeLayoutWithoutNotification();
            assertFalse(snapshot.matches(attributes, null, null, null));
        }
        VertexBuffer[] ordinary = {positions()};
        VulkanVertexSnapshot snapshot = new VulkanVertexSnapshot(ordinary, null, null, null, true);
        snapshot.close();
        snapshot.close();
        assertFalse(snapshot.matches(ordinary, null, null, null));
    }
}
