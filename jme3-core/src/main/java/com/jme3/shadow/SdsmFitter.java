/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.shadow;

import com.jme3.asset.AssetManager;
import com.jme3.math.Matrix4f;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.opengl.GL4;
import com.jme3.renderer.opengl.OpenGLSdsmFitter;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.renderer.rgi.RGISdsmFitter;
import com.jme3.texture.Texture;
import java.util.List;

/**
 * Context-owned asynchronous cascade fitting service.
 * The graphics backend owns the compute programs, synchronization and readback.
 * Calls and cleanup must remain on the owning render thread. Existing shadow
 * filters obtain this service automatically; they keep their original settings.
 * <pre>{@code
 * // 第一步：在渲染线程创建服务，通常由 SDSM 阴影过滤器自动完成。
 * SdsmFitter fitter = new SdsmFitter(renderer, assetManager);
 * // 第二步：提交当前深度；数据读取仍采用原来的多帧延迟策略。
 * fitter.fit(depthTexture, 4, cameraToLight, cameraNear, cameraFar);
 * SdsmFitter.SplitFitResult result = fitter.getResult(false);
 * // 第三步：销毁视口时释放，切换过滤器后重新创建；不可跨上下文共享。
 * fitter.cleanup();
 * }</pre>
 */
public class SdsmFitter {
    private final RGISdsmFitter backend;

    /**
     * Creates the current graphics backend's SDSM service.
     * @param renderer initialized renderer for this context
     * @param assetManager shader asset source
     * @throws UnsupportedOperationException if SDSM is unavailable
     */
    public SdsmFitter(Renderer renderer, AssetManager assetManager) {
        if (!(renderer instanceof RGIRenderer)) {
            throw new UnsupportedOperationException("SDSM requires an RGI fitting service");
        }
        backend = ((RGIRenderer) renderer).createSdsmFitter(assetManager);
    }

    /**
     * Retained for applications that explicitly supply a legacy OpenGL interface.
     * New callers should use the backend-neutral constructor.
     * @param gl OpenGL interface of the current context
     * @param renderer owner of the resources
     * @param assetManager shader asset source
     */
    @Deprecated
    public SdsmFitter(GL4 gl, Renderer renderer, AssetManager assetManager) {
        backend = new OpenGLSdsmFitter(gl, renderer, assetManager);
    }

    /**
     * Parameters used for a fit operation.
     */
    public static class FitParameters {
        public final Matrix4f cameraToLight;
        public final int splitCount;
        public final float cameraNear;
        public final float cameraFar;

        public FitParameters(Matrix4f cameraToLight, int splitCount, float cameraNear, float cameraFar) {
            this.cameraToLight = cameraToLight;
            this.splitCount = splitCount;
            this.cameraNear = cameraNear;
            this.cameraFar = cameraFar;
        }

        @Override
        public String toString() {
            return "FitParameters{" +
                    "cameraToLight=" + cameraToLight +
                    ", splitCount=" + splitCount +
                    ", cameraNear=" + cameraNear +
                    ", cameraFar=" + cameraFar +
                    '}';
        }
    }

    /**
     * Bounds for a single cascade split in light space.
     */
    public static class SplitBounds {
        public final float minX, minY, maxX, maxY;
        public final float minZ, maxZ;

        public SplitBounds(float minX, float minY, float maxX, float maxY, float minZ, float maxZ) {
            this.minX = minX;
            this.minY = minY;
            this.maxX = maxX;
            this.maxY = maxY;
            this.minZ = minZ;
            this.maxZ = maxZ;
        }

        public boolean isValid() {
            return minX != Float.POSITIVE_INFINITY && minY != Float.POSITIVE_INFINITY && minZ != Float.POSITIVE_INFINITY && maxX != Float.NEGATIVE_INFINITY && maxY != Float.NEGATIVE_INFINITY && maxZ != Float.NEGATIVE_INFINITY;
        }

        @Override
        public String toString() {
            return "SplitBounds{" +
                    "minX=" + minX +
                    ", minY=" + minY +
                    ", maxX=" + maxX +
                    ", maxY=" + maxY +
                    ", minZ=" + minZ +
                    ", maxZ=" + maxZ +
                    '}';
        }
    }

    /**
     * Information about where a cascade split starts/ends for blending.
     */
    public static class SplitInfo {
        public final float start;
        public final float end;

        public SplitInfo(float start, float end) {
            this.start = start;
            this.end = end;
        }

        @Override
        public String toString() {
            return "SplitInfo{" +
                    "start=" + start +
                    ", end=" + end +
                    '}';
        }
    }

    /**
     * Complete fit result for all cascades.
     */
    public static class SplitFit {
        public final List<SplitBounds> splits;
        public final float minDepth;
        public final float maxDepth;
        public final List<SplitInfo> cascadeStarts;

        public SplitFit(List<SplitBounds> splits, float minDepth, float maxDepth, List<SplitInfo> cascadeStarts) {
            this.splits = splits;
            this.minDepth = minDepth;
            this.maxDepth = maxDepth;
            this.cascadeStarts = cascadeStarts;
        }

        @Override
        public String toString() {
            return "SplitFit{" +
                    "splits=" + splits +
                    ", minDepth=" + minDepth +
                    ", maxDepth=" + maxDepth +
                    ", cascadeStarts=" + cascadeStarts +
                    '}';
        }
    }

    /**
     * Result of a fit operation, including parameters and computed fit.
     */
    public static class SplitFitResult {
        public final FitParameters parameters;
        public final SplitFit result;

        public SplitFitResult(FitParameters parameters, SplitFit result) {
            this.parameters = parameters;
            this.result = result;
        }

        @Override
        public String toString() {
            return "SplitFitResult{" +
                    "parameters=" + parameters +
                    ", result=" + result +
                    '}';
        }
    }

    /**
     * Submits a fit without changing the existing delayed readback policy.
     * @param depthTexture depth image of the current camera
     * @param splitCount number of cascades (one to four)
     * @param cameraToLight clip-to-light transform
     * @param cameraNear camera near distance
     * @param cameraFar camera far distance
     */
    public void fit(Texture depthTexture, int splitCount, Matrix4f cameraToLight,
            float cameraNear, float cameraFar) {
        backend.RGIFit(depthTexture, splitCount, cameraToLight, cameraNear, cameraFar);
    }

    /**
     * Retrieves the most recent completed fit.
     * @param wait whether waiting for pending work is allowed
     * @return completed fit, or null when no result is ready
     */
    public SplitFitResult getResult(boolean wait) {
        return backend.RGIGetResult(wait);
    }

    /** Releases this service's resources on the owning render thread. */
    public void cleanup() {
        backend.RGICleanup();
    }

    /**
     * Sets the original delayed-readback queue limit (default three).
     * @param maxFrameLag maximum retained frame lag
     */
    public void setMaxFrameLag(int maxFrameLag) {
        backend.RGISetMaxFrameLag(maxFrameLag);
    }
}
