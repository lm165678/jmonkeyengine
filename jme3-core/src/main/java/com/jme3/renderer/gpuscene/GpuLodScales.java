package com.jme3.renderer.gpuscene;

import com.jme3.post.WorldSettings;
import com.jme3.scene.Spatial;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Scene membership is resolved at registration, never during per-frame culling. */
final class GpuLodScales {
    private final Map<Spatial, Integer> overrides = new IdentityHashMap<>();
    private final List<Float> scales = new ArrayList<>(List.of(1f));

    boolean update(List<WorldSettings> worlds, float project) {
        int active = 0;
        boolean changed = scales.get(0) != project;
        for (WorldSettings world : worlds) {
            float value = world.getGpuLodThresholdScale();
            if (world.isEnabled() && value > 0f) {
                active++;
                Integer slot = overrides.get(world.getSpatial());
                if (slot == null || scales.get(slot) != value) {
                    changed = true;
                }
            }
        }
        if (!changed && active == overrides.size()) {
            return false;
        }
        overrides.clear();
        scales.clear();
        scales.add(project);
        for (WorldSettings world : worlds) {
            float value = world.getGpuLodThresholdScale();
            if (world.isEnabled() && value > 0f) {
                int slot = scales.indexOf(value);
                if (slot < 0) {
                    slot = scales.size();
                    scales.add(value);
                }
                // An explicit project-equivalent scale still blocks a parent override.
                overrides.put(world.getSpatial(), slot);
            }
        }
        return true;
    }

    int slot(Spatial source) {
        if (scales.size() > 1) {
            for (Spatial current = source; current != null; current = current.getParent()) {
                Integer slot = overrides.get(current);
                if (slot != null) {
                    return slot;
                }
            }
        }
        return 0;
    }

    float[] thresholds(float[] base, int slot) {
        float[] values = Arrays.copyOf(base, 8);
        float scale = scales.get(slot);
        for (int i = 0; i < base.length; i++) {
            values[i] *= scale;
        }
        return values;
    }

    // The low byte holds 1..8 levels. Mixed dispatches append two float scales
    // per uvec2 after the existing instance records, without another SSBO.
    int[] finish(int[] ranges, int uniformSlot) {
        if (uniformSlot == 0) {
            return ranges;
        }
        if (uniformSlot >= 0) {
            for (int i = 1; i < ranges.length; i += 2) {
                ranges[i] &= 255;
            }
            return ranges;
        }
        int[] packed = Arrays.copyOf(ranges, ranges.length + ((scales.size() + 1) & ~1));
        for (int i = 0; i < scales.size(); i++) {
            packed[ranges.length + i] = Float.floatToIntBits(scales.get(i));
        }
        return packed;
    }
}
