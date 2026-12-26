package com.jme3.cinematic;

import com.jme3.math.FastMath;
import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.scene.Spatial;
import com.jme3.collision.TerrainSurface;
import java.util.Arrays;

/**
 * Distance sampling for the SDK world-space route format.
 * Terrain routes use horizontal distance, so small height changes don't alter timing.
 */
final class PathSampler {
    private static final int STEPS = 32;
    private final MoviePath path;
    private final Spatial terrain;
    private final float[] lengths;
    private final int steps;
    private final Vector2f xz = new Vector2f();

    PathSampler(MoviePath path, Spatial root) {
        this.path = path;
        this.terrain = terrain(path, root);
        steps = path.curve == MoviePath.Curve.LINEAR ? 1 : STEPS;
        int spans = Math.max(0, path.points.size() - 1);
        lengths = new float[spans * steps + 1];
        if (spans > 0) {
            Vector3f prev = anchor(0);
            for (int i = 1; i < lengths.length; i++) {
                Vector3f p = evaluate((i - 1) / steps, ((i - 1) % steps + 1f) / steps);
                float distance = terrain == null ? prev.distance(p) : (float) Math.hypot(prev.x - p.x, prev.z - p.z);
                lengths[i] = lengths[i - 1] + distance;
                prev = p;
            }
            if (!Float.isFinite(length())) {
                throw new IllegalArgumentException("Path is too large");
            }
        }
    }

    private static Spatial terrain(MoviePath path, Spatial root) {
        if (path.terrain.isEmpty()) {
            return null;
        }
        Spatial terrain = MoviePlayback.resolve(root, path.terrain);
        if (!(terrain instanceof TerrainSurface)
                || Math.abs(terrain.getWorldRotation().getW()) < .999999f) {
            throw new IllegalArgumentException("Choose an unrotated TerrainQuad for ground projection");
        }
        return terrain;
    }

    float length() {
        return lengths[lengths.length - 1];
    }

    private Vector3f anchor(int i) {
        return path.points.get(Math.max(0, Math.min(i, path.points.size() - 1))).position;
    }

    static Vector3f handle(MoviePath path, int i, boolean outgoing) {
        MoviePath.Point p = path.points.get(i);
        Vector3f explicit = outgoing ? p.outgoing : p.incoming;
        if (explicit != null) {
            return explicit.clone();
        }
        Vector3f before = path.points.get(Math.max(0, i - 1)).position;
        Vector3f after = path.points.get(Math.min(i + 1, path.points.size() - 1)).position;
        float divisor = i == 0 || i + 1 == path.points.size() ? 3f : 6f;
        return after.subtract(before).multLocal((outgoing ? 1f : -1f) / divisor);
    }

    private Vector3f evaluate(int i, float t) {
        Vector3f a = anchor(i);
        Vector3f b = anchor(i + 1);
        if (t == 0 || t == 1) {
            return (t == 0 ? a : b).clone();
        }
        switch (path.curve) {
            case LINEAR:
                return new Vector3f().interpolateLocal(a, b, t);
            case CATMULL_ROM:
                return FastMath.interpolateCatmullRom(t, .5f, anchor(i - 1), a, b, anchor(i + 2));
            case BEZIER:
                return FastMath.interpolateBezier(t, a, a.add(handle(path, i, true)),
                        b.add(handle(path, i + 1, false)), b);
            default:
                throw new AssertionError(path.curve);
        }
    }

    Vector3f project(Vector3f point) {
        if (terrain != null) {
            float y = ((TerrainSurface) terrain).getHeight(xz.set(point.x, point.z));
            if (!Float.isFinite(y)) {
                throw new IllegalArgumentException("Path outside terrain at X=" + point.x + ", Z=" + point.z);
            }
            point.y = y + terrain.getWorldTranslation().y + path.clearance;
        }
        return point;
    }

    Vector3f segment(int index, float t) {
        return project(evaluate(index, t));
    }

    Vector3f position(float progress) {
        float d = progress * length();
        if (d <= 0 || length() == 0) {
            return project(anchor(0).clone());
        }
        if (d >= length()) {
            return project(anchor(path.points.size() - 1).clone());
        }
        int end = Arrays.binarySearch(lengths, d);
        if (end < 0) {
            end = -end - 1;
        }
        int start = end - 1;
        float span = lengths[end] - lengths[start];
        float fraction = span > 0 ? (d - lengths[start]) / span : 1;
        return segment(start / steps, (start % steps + fraction) / steps);
    }

    Vector3f tangent(float progress) {
        float delta = Math.min(.01f, .05f / Math.max(.01f, length()));
        return position(Math.min(1, progress + delta)).subtractLocal(position(Math.max(0, progress - delta)));
    }
}
