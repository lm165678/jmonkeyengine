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
package com.jme3.renderer.vulkan;

import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.renderer.rgi.RGITexture;
import com.jme3.texture.Texture2D;
import java.util.Objects;
import java.util.function.Function;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Explicit Vulkan compute interop on the renderer's device thread. Nothing is
 * installed on the frame or draw path. A recording proxy cannot grant access.
 * Use distinct, single-level, single-sample 2D images. The caller owns the
 * textures and all external pipelines and descriptors. Only the supplied
 * commands may use the borrowed image handles.
 * <pre>{@code
 * // 第一步：只在启用插件时，准备已写入的输入和独立的存储输出。
 * Texture2D result = new Texture2D(width, height, com.jme3.texture.Image.Format.RGBA16F);
 * result.setMinFilter(com.jme3.texture.Texture.MinFilter.BilinearNoMipMaps);
 * // 第二步：在设备线程的计算阶段录制。encode 由插件实现，示例见 TestVulkanNativeCompute。
 * VulkanNativeCompute.dispatch(renderer, new Texture2D[]{color}, new Texture2D[]{result},
 *         (commands, read, write) -> plugin.encode(commands, read[0], write[0]));
 * // 第三步：后续绘制可采样 result。停用时停止调用，延迟释放插件的 GPU 资源。
 * VulkanNativeCompute.retire(renderer, plugin::close);
 * }</pre>
 */
public final class VulkanNativeCompute {
    private VulkanNativeCompute() {
    }

    /** A borrowed Vulkan image and its matching whole-image view, valid during recording only. */
    public static final class Image {
        public final long image;
        public final long view;
        public final int format;
        public final int usage;
        public final int width;
        public final int height;

        Image(long image, long view, int format, int usage, int width, int height) {
            this.image = image;
            this.view = view;
            this.format = format;
            this.usage = usage;
            this.width = width;
            this.height = height;
        }
    }

    /** Records compute commands only. Inputs stay SHADER_READ_ONLY_OPTIMAL, outputs stay GENERAL. */
    @FunctionalInterface
    public interface Callback {
        /**
         * Bind all required compute state. Restore the supplied layouts and synchronize
         * any internal passes. Never submit, end, wait, retain handles or reenter the
         * renderer. A failure during encoding invalidates the command stream.
         */
        void record(VkCommandBuffer commands, Image[] inputs, Image[] outputs);
    }

    @FunctionalInterface
    interface Access {
        void use(VulkanDrv driver, Function<Texture2D, RGITexture> resolve);
    }

    static VulkanLegacyAdapter adapter(Renderer renderer) {
        if (renderer instanceof RGIRenderer
                && ((RGIRenderer) renderer).getRGI() instanceof VulkanLegacyAdapter) {
            return (VulkanLegacyAdapter) ((RGIRenderer) renderer).getRGI();
        }
        throw new UnsupportedOperationException("Requires the direct Vulkan renderer on its device thread");
    }

    /**
     * Ends the current legacy pass, records once in queue order and publishes the
     * outputs for shader reads without submitting or waiting. No implicit fallback.
     * The arrays specify descriptor order. Outputs must support storage writes.
     */
    public static void dispatch(Renderer renderer, Texture2D[] inputs, Texture2D[] outputs, Callback callback) {
        Objects.requireNonNull(callback, "callback");
        if (outputs.length == 0) {
            throw new IllegalArgumentException("Expected at least one compute output");
        }
        adapter(renderer).resolveTexture(true, (driver, resolve) -> {
            RGITexture[] handles = new RGITexture[inputs.length + outputs.length];
            for (int i = 0; i < handles.length; i++) {
                Texture2D texture = i < inputs.length ? inputs[i] : outputs[i - inputs.length];
                handles[i] = resolve.apply(Objects.requireNonNull(texture, "texture"));
            }
            driver.withNativeCompute(handles, inputs.length, callback, null);
        });
    }

    /**
     * Runs a non-throwing destructor on the device thread after previously
     * recorded GPU use has completed. Capture the specific retired instance.
     */
    public static void retire(Renderer renderer, Runnable release) {
        Objects.requireNonNull(release, "release");
        adapter(renderer).resolveTexture(true, (driver, resolve) -> driver.withNativeCompute(null, 0, null, release));
    }
}
