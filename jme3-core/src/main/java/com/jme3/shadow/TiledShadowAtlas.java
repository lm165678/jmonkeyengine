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
    private float[] views = new float[0];

    float[] prepareViews() {
        int count = 0;
        for (ShadowManager.Slot slot : lights) {
            count += slot.maps;
        }
        if (views.length != count * 20) {
            views = new float[count * 20];
        }
        int offset = 0;
        for (ShadowManager.Slot slot : lights) {
            for (int i = 0; i < slot.maps; i++) {
                var matrix = slot.renderer.lightViewProjectionsMatrices[i];
                matrix.set(slot.renderer.getShadowCam(i).getViewProjectionMatrix());
                for (int column = 0; column < 4; column++) {
                    for (int row = 0; row < 4; row++) {
                        views[offset++] = matrix.get(row, column);
                    }
                }
                views[offset++] = slot.x[i];
                views[offset++] = slot.y[i];
                views[offset++] = slot.tileSize;
                views[offset++] = slot.tileSize;
            }
        }
        return views;
    }

    // Round down in powers of two relative to the user's maximum, preserving
    // non-power-of-two settings. Hysteresis keeps small camera movements stable.
    static int resolution(int maximum, int last, float pixels) {
        int side = maximum;
        while (side >= 128) {
            int next = side / 2;
            if (pixels > next * (last == next ? 1.125f : .875f)) {
                break;
            }
            side = next;
        }
        return side;
    }

    static int requestedSize(Camera camera, Light light, int maximum, int last) {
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
            diameter /= distance - radius;
        }
        return resolution(maximum, last, diameter);
    }

    // Shed one resolution level from the largest tiles together so equally
    // important lights never exchange quality as their iteration order changes.
    boolean fit(int limit, long bytes) {
        while (!pack(limit, bytes)) {
            int largest = lights.get(0).tileSize;
            if (largest <= 64) {
                return false;
            }
            for (ShadowManager.Slot slot : lights) {
                if (slot.tileSize == largest) {
                    slot.tileSize = Math.max(64, largest / 2);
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
            area += (long) light.tileSize * light.tileSize * light.maps;
        }
        int largest = lights.get(0).tileSize;
        if (largest > limit || area > bytes / 4) {
            return false;
        }
        int columns = (int) Math.ceil(Math.sqrt(area) / largest);
        int width = Math.min(limit, columns * largest);
        int x = 0;
        int y = 0;
        int row = 0;
        int used = 0;
        for (ShadowManager.Slot light : lights) {
            for (int i = 0; i < light.maps; i++) {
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
        if (height > limit || (long) used * height > bytes / 4) {
            return false;
        }
        size.set(used, height);
        return true;
    }

    void allocate(Renderer renderer) {
        int width = (int) size.x;
        int height = (int) size.y;
        if (target != null && target.getWidth() == width && target.getHeight() == height) {
            return;
        }
        release(renderer);
        depth = new Texture2D(width, height, Image.Format.Depth32F);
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
