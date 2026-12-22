package com.jme3.scene.plugins.sdf;

import com.jme3.collision.TerrainSurface;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.mesh.IndexBuffer;
import java.nio.IntBuffer;
import java.util.concurrent.ConcurrentHashMap;

/** Shared read-only topology. Heights always come from the live position buffer. */
final class SdfGiTerrainIndices {
    private static final ConcurrentHashMap<Integer, IndexBuffer> GRIDS = new ConcurrentHashMap<>();

    private SdfGiTerrainIndices() {
    }

    static int side(Geometry geometry) {
        if (!(geometry instanceof TerrainSurface.GridPatch)
                || geometry.getMesh().getMode() != Mesh.Mode.TriangleStrip) {
            return 0;
        }
        int side = ((TerrainSurface.GridPatch) geometry).getSize();
        return side > 1 && Integer.bitCount(side - 1) == 1
                && (long) side * side == geometry.getMesh().getVertexCount() ? side : 0;
    }

    static IndexBuffer forStrip(Geometry geometry) {
        int side = side(geometry);
        if (side != 0) {
            return GRIDS.computeIfAbsent(side, SdfGiTerrainIndices::grid);
        }
        // Mesh handles alternating winding for indexed and sequential strips.
        IndexBuffer list = geometry.getMesh().getIndicesAsList();
        if (list.size() <= 0) {
            return IndexBuffer.wrapIndexBuffer(IntBuffer.allocate(0));
        }
        if (geometry.getMesh().getBuffer(VertexBuffer.Type.Index) == null) {
            return list;
        }
        IntBuffer result = IntBuffer.allocate(list.size());
        for (int i = 0; i + 2 < list.size(); i += 3) {
            int a = list.get(i);
            int b = list.get(i + 1);
            int c = list.get(i + 2);
            if (a != b && b != c && c != a) {
                result.put(a).put(b).put(c);
            }
        }
        result.flip();
        return IndexBuffer.wrapIndexBuffer(result.asReadOnlyBuffer());
    }

    private static IndexBuffer grid(int side) {
        int cells = Math.min(side - 1, 16);
        int step = (side - 1) / cells;
        IntBuffer result = IntBuffer.allocate(cells * cells * 6);
        for (int z = 0; z < side - 1; z += step) {
            for (int x = 0; x < side - 1; x += step) {
                int a = z * side + x;
                int b = a + step;
                int c = a + step * side;
                int d = c + step;
                result.put(a).put(c).put(b);
                result.put(b).put(c).put(d);
            }
        }
        result.flip();
        return IndexBuffer.wrapIndexBuffer(result.asReadOnlyBuffer());
    }
}
