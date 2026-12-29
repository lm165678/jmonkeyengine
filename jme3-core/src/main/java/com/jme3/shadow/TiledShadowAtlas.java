package com.jme3.shadow;

import com.jme3.light.Light;
import com.jme3.light.PointLight;
import com.jme3.light.SpotLight;
import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Renderer;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Depth-only, viewport-owned local shadow tiles. All faces of a light use the same LOD. */
final class TiledShadowAtlas {
    final List<ShadowManager.Slot> lights = new ArrayList<>();
    final Vector2f size = new Vector2f();
    FrameBuffer target;
    Texture2D depth;
    Image.Format format = Image.Format.Depth32F;
    boolean tetrahedral;
    boolean batched;
    float[] ranges = new float[0];
    private int underusedFrames;
    private float[] views = new float[0];

    float[] prepareViews() {
        int count = 0;
        for (ShadowManager.Slot slot : lights) {
            count += slot.projections();
        }
        if (views.length != count * 20) {
            views = new float[count * 20];
        }
        int offset = 0;
        if (ranges.length != lights.size() * 8) {
            ranges = new float[lights.size() * 8];
        }
        int lightIndex = 0;
        for (ShadowManager.Slot slot : lights) {
            PointLight point = slot.light instanceof PointLight ? (PointLight) slot.light : null;
            Vector3f center = point != null ? point.getPosition() : ((SpotLight) slot.light).getPosition();
            ranges[lightIndex] = center.x;
            ranges[lightIndex + 1] = center.y;
            ranges[lightIndex + 2] = center.z;
            // Spot projection has a planar far cap. A sphere of radius range
            // would clip the corners, so bound the whole far square.
            float radius;
            if (point != null) {
                radius = point.getRadius();
            } else {
                SpotLight spot = (SpotLight) slot.light;
                double tangent = Math.tan(spot.getSpotOuterAngle());
                radius = (float) (spot.getSpotRange() * Math.sqrt(1 + 2 * tangent * tangent));
            }
            ranges[lightIndex + 3] = radius;
            ranges[lightIndex + 4] = offset / 20;
            ranges[lightIndex + 5] = slot.projections();
            lightIndex += 8;
            for (int i = 0; i < slot.projections(); i++) {
                var matrix = slot.renderer.lightViewProjectionsMatrices[i];
                if (slot.tetrahedral) {
                    TetrahedralShadowProjection.project(matrix, point, i, slot.tileSize, slot.settings.getFilterRadius());
                } else {
                    matrix.set(slot.renderer.getShadowCam(i).getViewProjectionMatrix());
                }
                for (int column = 0; column < 4; column++) {
                    for (int row = 0; row < 4; row++) {
                        views[offset++] = matrix.get(row, column);
                    }
                }
                views[offset++] = slot.x[slot.tetrahedral ? 0 : i];
                views[offset++] = slot.y[slot.tetrahedral ? 0 : i];
                views[offset++] = slot.tileSize;
                views[offset++] = slot.tetrahedral ? -(i + 1) : slot.tileSize;
            }
        }
        return views;
    }

    // Round down in powers of two relative to the user's maximum, preserving
    // non-power-of-two settings. Hysteresis keeps small camera movements stable.
    static int resolution(int maximum, int last, float pixels) {
        int side = maximum;
        while (side >= 64) {
            int next = side / 2;
            if (pixels > next * (last > 0 && last <= next ? 1.125f : .875f)) {
                break;
            }
            side = next;
        }
        return side;
    }

    static int requestedSize(Camera camera, Light light, int maximum, int last, boolean tetrahedral) {
        Vector3f center;
        float radius;
        if (light instanceof PointLight) {
            PointLight point = (PointLight) light;
            center = point.getPosition();
            radius = point.getRadius();
        } else {
            SpotLight spot = (SpotLight) light;
            center = spot.getPosition();
            radius = spot.getSpotRange();
        }
        if (!(radius > 0f)) {
            return maximum;
        }
        float diameter = 2f * radius * ShadowManager.shadowScale(camera, 0f);
        if (!camera.isParallelProjection()) {
            float distance = camera.getLocation().distance(center);
            if (distance <= radius) {
                return maximum;
            }
            diameter /= (float) Math.sqrt((distance - radius) * (distance + radius));
        }
        if (light instanceof PointLight && !tetrahedral) {
            // Six independent squares divide the projected footprint. A
            // tetrahedron already shares one square across its four faces.
            diameter *= 0.5f;
        } else if (light instanceof SpotLight) {
            diameter *= Math.min(1f, (float) Math.tan(((SpotLight) light).getSpotOuterAngle()));
        }
        return resolution(maximum, last, diameter);
    }

    // Shed one resolution level from the largest tiles together so equally
    // important lights never exchange quality as their iteration order changes.
    boolean fit(int limit, long bytes) {
        while (!pack(limit, bytes)) {
            int largest = lights.get(0).tileSize;
            if (largest <= 32) {
                return false;
            }
            for (ShadowManager.Slot slot : lights) {
                if (slot.tileSize == largest) {
                    slot.tileSize = Math.max(32, largest / 2);
                }
            }
        }
        return true;
    }

    /** Pack largest first, keeping each face inside a single scissored rectangle. */
    boolean pack(int limit, long bytes) {
        lights.sort(Comparator.comparingInt((ShadowManager.Slot s) -> s.tileSize).reversed()
                .thenComparingInt(s -> System.identityHashCode(s.light)));
        long area = 0;
        for (ShadowManager.Slot light : lights) {
            area += (long) light.tileSize * light.tileSize * light.tiles();
        }
        int largest = lights.get(0).tileSize;
        if (largest > limit || area > bytes / bytesPerTexel()) {
            return false;
        }
        int columns = (int) Math.ceil(Math.sqrt(area) / largest);
        int width = Math.min(limit, columns * largest);
        int x = 0;
        int y = 0;
        int row = 0;
        int used = 0;
        for (ShadowManager.Slot light : lights) {
            for (int i = 0; i < light.tiles(); i++) {
                if (x + light.tileSize > width) {
                    y += row;
                    row = 0;
                    x = 0;
                }
                light.x[i] = x;
                light.y[i] = y;
                x += light.tileSize;
                row = Math.max(row, light.tileSize);
                used = Math.max(used, x);
            }
        }
        int height = y + row;
        if (height > limit || (long) used * height > bytes / bytesPerTexel()) {
            return false;
        }
        size.set(used, height);
        return true;
    }

    int bytesPerTexel() {
        return format == Image.Format.Depth16 ? 2 : 4;
    }

    void allocate(Renderer renderer, long budget) {
        int width = (int) size.x;
        int height = (int) size.y;
        if (target != null && depth.getImage().getFormat() == format
                && target.getWidth() >= width && target.getHeight() >= height) {
            long capacity = (long) target.getWidth() * target.getHeight();
            if ((long) width * height * 2 >= capacity) {
                underusedFrames = 0;
            } else {
                underusedFrames++;
            }
            if (capacity * bytesPerTexel() <= budget && underusedFrames < 120) {
                size.set(target.getWidth(), target.getHeight());
                return;
            }
        }
        release(renderer);
        underusedFrames = 0;
        depth = new Texture2D(width, height, format);
        depth.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        depth.setMagFilter(Texture.MagFilter.Nearest);
        target = new FrameBuffer(width, height, 1);
        target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(depth));
    }

    void release(Renderer renderer) {
        if (target != null) {
            renderer.deleteFrameBuffer(target);
            depth.getImage().dispose();
            target = null;
            depth = null;
        }
    }
}
