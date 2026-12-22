package com.jme3.scene.plugins.sdf;

import com.jme3.bounding.BoundingBox;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;

/** Union of old and new world bounds, clipped to one logical ring at a time. */
final class SdfGiDirtyRegion {
    private final Vector3f low = new Vector3f();
    private final Vector3f high = new Vector3f();
    private final Vector3f corner = new Vector3f();
    final Vector3f begin = new Vector3f();
    final Vector3f end = new Vector3f();
    boolean active;

    SdfGiDirtyRegion() {
        reset();
    }

    void reset() {
        low.set(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
        high.set(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
        active = false;
    }

    boolean includeInterior(BoundingBox box, Vector3f min, Vector3f max) {
        box.getMin(corner);
        if (!(corner.x > min.x && corner.y > min.y && corner.z > min.z)) {
            return false;
        }
        low.minLocal(corner);
        box.getMax(corner);
        if (!(corner.x < max.x && corner.y < max.y && corner.z < max.z)) {
            return false;
        }
        high.maxLocal(corner);
        return true;
    }

    // Include one cell for conservative triangle coverage. Visibility uses
    // whole probe blocks because the face scratch buffer is shared by levels.
    boolean clip(Vector3f origin, float step, float scaleY, int size, int block) {
        active = false;
        for (int axis = 0; axis < 3; axis++) {
            float factor = axis == 1 ? scaleY : 1f;
            float first = (low.get(axis) / factor - origin.get(axis)) / step;
            float last = (high.get(axis) / factor - origin.get(axis)) / step;
            if (first >= size + 1 || last < -1) {
                return false;
            }
            begin.set(axis, (float) Math.floor(Math.max(0f, first - 1) / block) * block);
            end.set(axis, (float) Math.ceil(Math.min(size, Math.floor(last) + 2) / block) * block);
        }
        active = true;
        return true;
    }

    int cells() {
        return (int) ((end.x - begin.x) * (end.y - begin.y) * (end.z - begin.z));
    }

    void bind(Material material) {
        if (active) {
            material.setVector3("DirtyBegin", begin);
            material.setVector3("DirtyEnd", end);
        } else if (material.getParam("DirtyBegin") != null) {
            material.clearParam("DirtyBegin");
            material.clearParam("DirtyEnd");
        }
    }
}
