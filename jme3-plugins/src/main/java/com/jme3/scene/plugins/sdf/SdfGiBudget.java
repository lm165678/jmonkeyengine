package com.jme3.scene.plugins.sdf;

import com.jme3.renderer.Caps;
import com.jme3.renderer.Renderer;

/** One asynchronous sample every four frames. Never wait for a query or nest a profiler. */
final class SdfGiBudget {
    private int[] queries;
    private boolean pending;
    private boolean recording;
    private int cooldown;
    private int limit;
    private int measuredCount;
    private float target;
    float lastMs = -1f;

    int begin(Renderer renderer, SDFGISettings settings) {
        int maximum = settings.getMaxProbesPerFrame();
        if (settings.getGpuTargetMs() == 0f || !renderer.getCaps().contains(Caps.GpuTimerQuery)) {
            release(renderer);
            return maximum;
        }
        if (target != settings.getGpuTargetMs() || limit == 0) {
            release(renderer);
            target = settings.getGpuTargetMs();
            limit = maximum;
        }
        limit = Math.min(maximum, limit);
        if (renderer.isProfilingActive()) {
            return limit;
        }
        if (pending && renderer.isTaskResultAvailable(queries[0])) {
            lastMs = renderer.getProfilingTime(queries[0]) / 1e6f;
            limit = adjust(measuredCount, maximum, target, lastMs);
            pending = false;
        }
        if (cooldown > 0) {
            cooldown--;
        } else if (!pending) {
            if (queries == null) {
                queries = renderer.generateProfilingTasks(1);
            }
            renderer.startProfiling(queries[0]);
            measuredCount = limit;
            recording = true;
        }
        return limit;
    }

    static int adjust(int count, int maximum, float targetMs, float elapsedMs) {
        if (elapsedMs > 1.1f * targetMs) {
            count = Math.max(1, count - Math.max(1, count / 5));
        } else if (elapsedMs < 0.85f * targetMs) {
            count += Math.max(1, count / 8);
        }
        return Math.min(maximum, count);
    }

    void end(Renderer renderer) {
        if (recording) {
            renderer.stopProfiling();
            pending = true;
            recording = false;
            cooldown = 3;
        }
    }

    void release(Renderer renderer) {
        if (queries != null) {
            renderer.deleteProfilingTasks(queries);
            queries = null;
        }
        pending = false;
        cooldown = 0;
        limit = 0;
        lastMs = -1f;
    }
}
