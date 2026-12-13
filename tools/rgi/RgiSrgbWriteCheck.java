/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.system.JmeSystem;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.ui.Picture;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;

/**
 * Offscreen Vulkan regression for linear and sRGB attachment views.
 * Run on one thread with the engine examples classpath and Vulkan natives.
 * <pre>{@code
 * // 第一步：在引擎根目录编译独立测试。
 * javac --release 17 -cp <classpath> -d build/srgb tools/rgi/RgiSrgbWriteCheck.java
 * // 第二步：开启绘制记录缓存，验证同一材质跨颜色空间切换后仍正确。
 * java -Djme.vulkan.retainedGeometry=true -cp "build/srgb;<classpath>" com.jme3.renderer.vulkan.RgiSrgbWriteCheck
 * // 第三步：检查 RGI_SRGB_WRITE_OK；测试结束后自动关闭设备。
 * }</pre>
 */
public final class RgiSrgbWriteCheck {
    private static final ColorRGBA COLOR = new ColorRGBA(.18f, .0031308f, .5f, .4f);

    public static void main(String[] args) {
        VulkanDrv device = new VulkanDrv();
        try {
            Renderer renderer = device.RGICreateRenderer();
            renderer.initialize();
            FrameBuffer main = new FrameBuffer(8, 8, 1);
            main.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
            device.setDefaultFrameBuffer(main);
            RenderManager manager = new RenderManager(renderer);
            manager.setCamera(new Camera(8, 8), true);
            Picture quad = new Picture("sRGB main attachment");
            quad.setWidth(8);
            quad.setHeight(8);
            Material material = new Material(JmeSystem.newAssetManager(JmeSystem.getPlatformAssetConfigURL()),
                    "Common/MatDefs/Misc/Unshaded.j3md");
            material.setColor("Color", COLOR);
            material.getAdditionalRenderState().setDepthTest(false);
            material.getAdditionalRenderState().setDepthWrite(false);
            quad.setMaterial(material);
            quad.updateGeometricState();
            renderer.setBackgroundColor(COLOR);
            for (boolean encoded : new boolean[]{false, true, false}) {
                renderer.setMainFrameBufferSrgb(encoded);
                if (renderer.isMainFrameBufferSrgb() != encoded) {
                    throw new AssertionError("Unexpected main attachment policy");
                }
                renderer.clearBuffers(true, false, false);
                renderer.setMainFrameBufferSrgb(!encoded);
                verify(renderer, encoded);
                renderer.setMainFrameBufferSrgb(encoded);
                renderer.setBackgroundColor(ColorRGBA.Black);
                renderer.clearBuffers(true, false, false);
                manager.renderGeometry(quad);
                manager.renderGeometry(quad);
                verify(renderer, encoded);
                renderer.setBackgroundColor(COLOR);
                renderer.postFrame();
            }
            renderer.deleteFrameBuffer(main);
            System.out.println("RGI_SRGB_WRITE_OK");
        } finally {
            device.RGICloseResourceCommands();
        }
    }

    private static void verify(Renderer renderer, boolean encoded) {
        ByteBuffer pixels = BufferUtils.createByteBuffer(8 * 8 * 4);
        renderer.readFrameBufferWithFormat(null, pixels, Image.Format.RGBA8);
        int[] expected = encoded ? new int[]{118, 10, 188, 102} : new int[]{46, 1, 128, 102};
        for (int i = 0; i < pixels.capacity(); i++) {
            int channel = pixels.get(i) & 0xff;
            if (Math.abs(channel - expected[i % 4]) > 1) {
                throw new AssertionError("sRGB=" + encoded + ", byte " + i + " was " + channel);
            }
        }
    }
}
