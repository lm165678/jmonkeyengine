package com.jme3.shadow;

import com.jme3.light.PointLight;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector3f;

/** Four equal solid angles, each projected into one guarded triangle of a square. */
final class TetrahedralShadowProjection {
    private static final float N = 0.57735026919f;
    private static final float[][] AXES = {
        {N, N, N}, {N, -N, -N}, {-N, N, -N}, {-N, -N, N}
    };

    private TetrahedralShadowProjection() {
    }

    // For the dominant axis i, w = dot(axis[i], direction). The other three
    // differences (w - dot(axis[j], direction)) / 4 are nonnegative and sum
    // to w. Map these barycentrics to the top, bottom, right or left wedge.
    static void project(Matrix4f matrix, PointLight light, int face, int size, int radius) {
        float[] axis = AXES[face];
        float[] left = AXES[(face + 1) & 3];
        float[] right = AXES[(face + 2) & 3];
        // A separable tent reaches radius + 1 along EACH axis. At a diagonal
        // the worst-case change in y - abs(x) is the sum of both extents.
        float margin = 2f * (radius + 1.0625f) / size;
        float inset = 2f * margin;
        float scale = 1f - inset - margin;
        float far = light.getRadius();
        float near = Math.min(0.1f, far * 0.125f);
        float depthScale = (far + near) / (far - near);
        for (int c = 0; c < 3; c++) {
            float u = (left[c] - right[c]) * (0.25f * scale);
            float v = (2f * axis[c] - left[c] - right[c]) * (0.25f * scale) + inset * axis[c];
            if (face == 1 || face == 3) {
                v = -v;
            }
            matrix.set(0, c, face < 2 ? u : v);
            matrix.set(1, c, face < 2 ? v : u);
            matrix.set(2, c, depthScale * axis[c]);
            matrix.set(3, c, axis[c]);
        }
        Vector3f p = light.getPosition();
        for (int row = 0; row < 4; row++) {
            float translation = -(matrix.get(row, 0) * p.x + matrix.get(row, 1) * p.y + matrix.get(row, 2) * p.z);
            if (row == 2) {
                translation -= 2f * far * near / (far - near);
            }
            matrix.set(row, 3, translation);
        }
    }
}
