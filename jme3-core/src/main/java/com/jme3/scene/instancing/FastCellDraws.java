package com.jme3.scene.instancing;

import com.jme3.bounding.BoundingBox;
import com.jme3.math.Matrix4f;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.scene.VertexBuffer;
import com.jme3.util.BufferUtils;
import java.nio.FloatBuffer;

/** Legacy hardware instancing. Camera movement never decodes individual slots. */
final class FastCellDraws {
    static final class Chunk {
        final FloatBuffer matrices;
        final BoundingBox bounds = new BoundingBox();
        final Vector3f low = new Vector3f(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
        final Vector3f high = new Vector3f(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);

        Chunk(int count) {
            matrices = FloatBuffer.allocate(Math.multiplyExact(16, count));
        }
    }

    private final Transform parent = new Transform();
    private final Vector3f eye = new Vector3f();
    private long revision = -1;
    private float radius;

    int prepare(FastInstancedNode.Batch batch, InstancePages source, Camera camera) {
        if (!parent.equals(batch.getWorldTransform()) || radius != batch.modelRadius()) {
            parent.set(batch.getWorldTransform());
            radius = batch.modelRadius();
            revision = -1;
        }
        if (revision != source.revision) {
            refresh(source, batch.lightmapPage);
            revision = source.revision;
        }
        VertexBuffer buffer = batch.getTransformUserInstanceData();
        FloatBuffer data = (FloatBuffer) buffer.getData();
        data.clear();
        int planes = camera == null ? 0 : camera.getPlaneState();
        try {
            data = collect(source, camera, batch.getDistanceCull(), data);
        } finally {
            if (camera != null) {
                camera.setPlaneState(planes);
            }
        }
        data.flip();
        buffer.updateData(data);
        return data.limit() / 16;
    }

    private FloatBuffer collect(InstancePages source, Camera cam, float limit, FloatBuffer data) {
        Vector3f scale = parent.getScale();
        float min = Math.min(Math.abs(scale.x), Math.abs(scale.z));
        if (cam != null && limit > 0f && min > 0f && scale.y != 0f) {
            parent.transformInverseVector(cam.getLocation(), eye);
            // Project a conservative camera window onto the local XZ grid.
            double reach = (limit + radius * source.maxScale * InstancePages.largest(scale)) / min;
            int x0 = (int) Math.floor((eye.x - reach) / source.size);
            int x1 = (int) Math.floor((eye.x + reach) / source.size);
            int z0 = (int) Math.floor((eye.z - reach) / source.size);
            int z1 = (int) Math.floor((eye.z + reach) / source.size);
            if ((1.0 + x1 - x0) * (1.0 + z1 - z0) < source.cells.size()) {
                for (long x = x0; x <= x1; x++) {
                    for (long z = z0; z <= z1; z++) {
                        InstancePages.Cell cell = source.cells.get(InstancePages.key((int) x, (int) z));
                        if (cell != null) {
                            data = append(cell.draw, cam, limit, data);
                        }
                    }
                }
                return data;
            }
        }
        for (InstancePages.Cell cell : source.cells.values()) {
            data = append(cell.draw, cam, limit, data);
        }
        return data;
    }

    private static FloatBuffer append(Chunk chunk, Camera cam, float distance, FloatBuffer data) {
        if (cam != null) {
            cam.setPlaneState(0);
            if ((distance > 0f && chunk.bounds.distanceToEdge(cam.getLocation()) > distance)
                    || cam.contains(chunk.bounds) == Camera.FrustumIntersect.Outside) {
                return data;
            }
        }
        float[] block = chunk.matrices.array();
        if (data.remaining() < block.length) {
            data = BufferUtils.ensureLargeEnough(data, Math.max(block.length, data.capacity()));
        }
        return data.put(block);
    }

    // Only called on activation or changes. Rebuild affected cells independently
    // of visibility, so entering a new cell during flight has no per-slot cost.
    private void refresh(InstancePages source, InstanceLightmaps.Page atlas) {
        Transform world = new Transform();
        Matrix4f matrix = new Matrix4f();
        for (InstancePages.Cell cell : source.cells.values()) {
            if (revision < 0 || cell.draw == null) {
                cell.draw = new Chunk(cell.count);
            }
        }
        for (InstancePages.Page page : source.pages) {
            if (page.owner == null || !page.owner.draw.matrices.hasRemaining()) {
                continue;
            }
            Chunk chunk = page.owner.draw;
            FloatBuffer data = chunk.matrices;
            for (long bits = page.mask; bits != 0; bits &= bits - 1) {
                int offset = InstancePages.HEADER + InstancePages.STRIDE * Long.numberOfTrailingZeros(bits);
                InstancePages.decode(page.data, offset, world).combineWithParent(parent);
                world.toTransformMatrix(matrix);
                Quaternion q = world.getRotation();
                data.put(matrix.m00).put(matrix.m10).put(matrix.m20).put(-q.getX());
                data.put(matrix.m01).put(matrix.m11).put(matrix.m21).put(-q.getY());
                data.put(matrix.m02).put(matrix.m12).put(matrix.m22).put(-q.getZ());
                data.put(matrix.m03).put(matrix.m13).put(matrix.m23).put(q.getW());
                if (atlas != null) {
                    int address = page.index * InstancePages.WIDTH + Long.numberOfTrailingZeros(bits);
                    int tile = atlas.tileAt(source.idAt(address));
                    int pos = data.position() - 16;
                    float[] matrixData = data.array();
                    atlas.pack(tile, matrixData, pos);
                }
                Vector3f p = world.getTranslation();
                float r = radius * InstancePages.largest(world.getScale());
                chunk.low.set(Math.min(chunk.low.x, p.x - r), Math.min(chunk.low.y, p.y - r),
                        Math.min(chunk.low.z, p.z - r));
                chunk.high.set(Math.max(chunk.high.x, p.x + r), Math.max(chunk.high.y, p.y + r),
                        Math.max(chunk.high.z, p.z + r));
            }
            if (!data.hasRemaining()) {
                chunk.bounds.setMinMax(chunk.low, chunk.high);
            }
        }
    }
}
