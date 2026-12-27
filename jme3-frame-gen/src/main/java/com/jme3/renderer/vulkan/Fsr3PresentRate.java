/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

/** Display-only sample of existing successful presents, read on the display owner thread. */
final class Fsr3PresentRate {
    private static final long WINDOW = 500_000_000L;
    private static final long STALE = 1_500_000_000L;
    private long start;
    private long startCount;
    private long lastSample;
    private long lastGenerated = -1;
    private long lastCount;
    private double rate;

    void reset() {
        lastGenerated = -1;
        rate = 0;
    }

    // Sample once per GUI update. A real-only frame (e.g. history reset)
    // restores the normal label until interpolation has a fresh window.
    void sample(long now, long presents, long generated) {
        long elapsed = now - start;
        if (lastGenerated < 0 || generated <= lastGenerated || presents <= lastCount
                || now - lastSample >= STALE || now - lastSample < 0) {
            start = now;
            startCount = presents;
            rate = 0;
        } else if (elapsed >= WINDOW) {
            rate = (presents - startCount) * 1_000_000_000.0 / elapsed;
            start = now;
            startCount = presents;
        }
        lastSample = now;
        lastGenerated = generated;
        lastCount = presents;
    }

    double fps(long now) {
        return now - lastSample < STALE ? rate : 0;
    }
}
