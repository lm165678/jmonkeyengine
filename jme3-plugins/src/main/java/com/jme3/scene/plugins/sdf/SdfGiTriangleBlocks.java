package com.jme3.scene.plugins.sdf;

import com.jme3.asset.AssetManager;
import com.jme3.material.Material;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.shader.bufferobject.BufferObject;

/**
 * World bounds for the voxelizer's groups of 64 consecutive triangles.
 * Rebuild on the render thread after replacing the mesh snapshot. Scrolling
 * either grid reuses these bounds without reordering surface IDs.
 */
final class SdfGiTriangleBlocks implements AutoCloseable {
    private static final int GROUP_SIZE = 64;
    private final RenderManager manager;
    private final Material reduce;
    private final BufferObject bounds = new BufferObject();

    SdfGiTriangleBlocks(AssetManager assets, RenderManager manager) {
        this.manager = manager;
        reduce = new Material(assets, "Common/MatDefs/SdfGi/TriangleBlocks.j3md");
        reduce.setShaderStorageBufferObject("TriangleBounds", bounds);
    }

    void update(BufferObject triangles, int count) {
        if (count == 0) {
            return;
        }
        int groups = (count + GROUP_SIZE - 1) / GROUP_SIZE;
        int bytes = groups * 2 * 4 * Float.BYTES;
        if (bounds.getDataSize() < bytes) {
            bounds.initializeEmpty(bytes);
            bounds.setUpdateNeeded();
        }
        reduce.setShaderStorageBufferObject("VoxelTriangles", triangles);
        reduce.setInt("TriangleCount", count);
        reduce.dispatchCompute(manager, groups, 1, 1);
        manager.getRenderer().resourceBarrier(RGIBarrier.STORAGE_BUFFER);
    }

    /** Two vec4 entries per workgroup, minimum followed by maximum. */
    BufferObject bounds() {
        return bounds;
    }

    @Override
    public void close() {
        if (bounds.getId() < 0) {
            manager.getRenderer().deleteBuffer(bounds);
        }
        bounds.dispose();
    }
}
