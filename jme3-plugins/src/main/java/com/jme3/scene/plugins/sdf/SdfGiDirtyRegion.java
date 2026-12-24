package com.jme3.scene.plugins.sdf;

import com.jme3.bounding.BoundingBox;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;

/**
 * Clip old and new placements to each ring. Keep the full envelope for
 * distance propagation, but skip unchanged strips in the raster dispatch.
 */
final class SdfGiDirtyRegion {
    private float[] boxes = new float[48];
    private int used;
    private final Vector3f corner = new Vector3f();
    final Vector3f begin = new Vector3f();
    final Vector3f end = new Vector3f();
    // Half-open X and Z intervals between opposite rows of moved instances.
    // Both clear/resolve and rasterization must preserve these cells.
    final Vector4f gap = new Vector4f();
    boolean active;

    SdfGiDirtyRegion() {
        reset();
    }

    void reset() {
        used = 0;
        active = false;
    }

    boolean includeInterior(BoundingBox box, Vector3f min, Vector3f max) {
        box.getMin(corner);
        if (!(corner.x > min.x && corner.y > min.y && corner.z > min.z)) {
            return false;
        }
        // Copy both endpoints before the caller reuses the previous placement.
        if (used == boxes.length) {
            boxes = java.util.Arrays.copyOf(boxes, used * 2);
        }
        boxes[used] = corner.x;
        boxes[used + 1] = corner.y;
        boxes[used + 2] = corner.z;
        box.getMax(corner);
        if (!(corner.x < max.x && corner.y < max.y && corner.z < max.z)) {
            return false;
        }
        boxes[used + 3] = corner.x;
        boxes[used + 4] = corner.y;
        boxes[used + 5] = corner.z;
        used += 6;
        return true;
    }

    // Include one cell for conservative triangle coverage. Visibility uses
    // whole probe blocks because the face scratch buffer is shared by levels.
    boolean clip(Vector3f origin, float step, float scaleY, int size, int block) {
        active = false;
        begin.set(size + 1, size + 1, size + 1);
        end.set(-1, -1, -1);
        gap.set(0, 0, 0, 0);
        float middle = size * 0.5f;
        float left = -1;
        float right = size + 1;
        float back = -1;
        float front = size + 1;
        for (int i = 0; i < used; i += 6) {
            float x = (boxes[i] - origin.x) / step;
            float y = (boxes[i + 1] / scaleY - origin.y) / step;
            float z = (boxes[i + 2] - origin.z) / step;
            if (x >= size + 1 || y >= size + 1 || z >= size + 1) {
                continue;
            }
            float u = (boxes[i + 3] - origin.x) / step;
            float v = (boxes[i + 4] / scaleY - origin.y) / step;
            float w = (boxes[i + 5] - origin.z) / step;
            if (u < -1 || v < -1 || w < -1) {
                continue;
            }
            begin.minLocal(corner.set(x, y, z));
            end.maxLocal(corner.set(u, v, w));
            // Recycled ground cover typically moves from one edge to the
            // other. Partition by lower bound, keeping straddlers intact.
            if (x < middle) {
                left = Math.max(left, u);
            } else {
                right = Math.min(right, x);
            }
            if (z < middle) {
                back = Math.max(back, w);
            } else {
                front = Math.min(front, z);
            }
            active = true;
        }
        if (active) {
            for (int axis = 0; axis < 3; axis++) {
                begin.set(axis, (float) Math.floor(Math.max(0f, begin.get(axis) - 1) / block) * block);
                end.set(axis, (float) Math.ceil(Math.min(size, Math.floor(end.get(axis)) + 2) / block) * block);
            }
            int alignment = Math.max(4, block);
            float x0 = gapStart(left, alignment);
            float x1 = gapEnd(right, alignment);
            float z0 = gapStart(back, alignment);
            float z1 = gapEnd(front, alignment);
            if (x0 > begin.x && x1 < end.x && x0 < x1) {
                gap.x = x0;
                gap.z = x1;
            }
            if (z0 > begin.z && z1 < end.z && z0 < z1) {
                gap.y = z0;
                gap.w = z1;
            }
        }
        return active;
    }

    private static float gapStart(float high, int alignment) {
        return (float) Math.ceil((Math.floor(high) + 2) / alignment) * alignment;
    }

    private static float gapEnd(float low, int alignment) {
        return (float) Math.floor((low - 1) / alignment) * alignment;
    }

    int width() {
        return (int) (end.x - begin.x - (gap.z - gap.x));
    }

    int depth() {
        return (int) (end.z - begin.z - (gap.w - gap.y));
    }

    int cells() {
        return (int) (width() * (end.y - begin.y) * depth());
    }

    void bind(Material material) {
        if (active) {
            material.setVector3("DirtyBegin", begin);
            material.setVector3("DirtyEnd", end);
            material.setVector4("DirtyGap", gap);
        } else if (material.getParam("DirtyBegin") != null) {
            material.clearParam("DirtyBegin");
            material.clearParam("DirtyEnd");
            material.clearParam("DirtyGap");
        }
    }
}
