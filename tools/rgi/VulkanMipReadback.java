/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.app.SimpleApplication;
import com.jme3.renderer.rgi.RGITexture;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL30.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Low-level finite mip diagnostic, not an application material API or FPS test.
 * Reads encoded mip bytes before filtering/shading to separate generation from
 * sampling. Reflection accesses diagnostic-only backend internals; production
 * callers must use Material/RGI APIs. No existing shaders or assets are changed.
 * Run with the examples/native classpath and -Drgi.mips.output=PATH (default
 * build/rgi-raw-mip-diagnostic). nativeFolder selects an existing extracted
 * native directory (default build/rgi-execution-20261204/natives).
 * Optional rgi.mips.scene=Scenes/Example.j3o and assetRoot=PATH check supplied
 * 2D BC/RGBA8 material mip payloads instead of the synthetic generation fixture.
 * Other formats are explicitly counted as skipped, never silently accepted.
 * rgi.mips.decodeNormals=true restricts the scene diagnostic to NormalMap images
 * and also compares decoded linear texels using a same-size nearest blit.
 * All native work occurs on the application callback thread; both devices close.
 */
public final class VulkanMipReadback extends SimpleApplication {
    public static void main(String[] args) {
        com.jme3.system.NativeLibraryLoader.setCustomExtractionFolder(
                Path.of(System.getProperty("nativeFolder", "build/rgi-execution-20261204/natives"))
                        .toAbsolutePath().toString());
        com.jme3.system.NativeLibraryLoader.setExtractNativeLibraries(false);
        VulkanMipReadback app = new VulkanMipReadback();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setResolution(32, 32);
        settings.setAudioRenderer(null);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        getSceneServices().setEnabled(false);
        VulkanDrv driver = null;
        boolean failed = false;
        try {
            Path output = Path.of(System.getProperty("rgi.mips.output", "build/rgi-raw-mip-diagnostic"));
            Files.createDirectories(output);
            driver = new VulkanDrv();
            String scene = System.getProperty("rgi.mips.scene");
            if (scene != null) {
                readSceneMips(driver, scene);
                System.out.println("MIP_DIAGNOSTIC_COMPLETE acceptance=false");
                return;
            }
            for (boolean srgb : new boolean[]{false, true}) {
                ByteBuffer base = BufferUtils.createByteBuffer(64 * 64 * 4);
                for (int y = 0; y < 64; y++) {
                    for (int x = 0; x < 64; x++) {
                        base.put((byte) (x * 17 + y * 3)).put((byte) (x * 5 + y * 7))
                                .put((byte) (x * 11 + y * 13)).put((byte) 255);
                    }
                }
                base.flip();
                int texture = glGenTextures();
                glBindTexture(GL_TEXTURE_2D, texture);
                glTexImage2D(GL_TEXTURE_2D, 0, srgb ? 0x8C43 : GL_RGBA8,
                        64, 64, 0, GL_RGBA, GL_UNSIGNED_BYTE, base);
                glGenerateMipmap(GL_TEXTURE_2D);
                if (srgb) {
                    readGlBlitMips(base, output);
                    glBindTexture(GL_TEXTURE_2D, texture);
                }
                Image image = new Image(Image.Format.RGBA8, 64, 64, base, ColorSpace.sRGB);
                try (VulkanTextureData data = new VulkanTextureData(image, true)) {
                    RGITexture sampled = driver.createTexture(data, srgb);
                    for (int level = 0; level < 7; level++) {
                        int size = Math.max(1, 64 >> level);
                        ByteBuffer gl = BufferUtils.createByteBuffer(size * size * 4);
                        glGetTexImage(GL_TEXTURE_2D, level, GL_RGBA, GL_UNSIGNED_BYTE, gl);
                        byte[] reference = new byte[gl.remaining()];
                        gl.get(reference);
                        byte[] actual = read(driver, sampled, level, size);
                        Files.write(output.resolve("gl-" + srgb + "-" + level + ".rgba"), reference);
                        Files.write(output.resolve("vk-" + srgb + "-" + level + ".rgba"), actual);
                        int changed = 0;
                        int max = 0;
                        for (int i = 0; i < actual.length; i++) {
                            int delta = Math.abs((actual[i] & 255) - (reference[i] & 255));
                            changed += delta == 0 ? 0 : 1;
                            max = Math.max(max, delta);
                        }
                        System.out.println("MIP_BYTES srgb=" + srgb + " level=" + level
                                + " changed=" + changed + " max=" + max);
                    }
                    driver.RGIDestroyResource(sampled);
                } finally {
                    glDeleteTextures(texture);
                }
            }
            System.out.println("MIP_DIAGNOSTIC_COMPLETE acceptance=false");
        } catch (Throwable failure) {
            failure.printStackTrace();
            failed = true;
        } finally {
            if (driver != null) {
                driver.RGICloseResourceCommands();
            }
            stop();
        }
        if (failed) {
            System.exit(2);
        }
    }

    private void readSceneMips(VulkanDrv driver, String sceneName) throws Exception {
        assetManager.registerLocator(System.getProperty("assetRoot"), com.jme3.asset.plugins.FileLocator.class);
        com.jme3.scene.Spatial scene = assetManager.loadModel(sceneName);
        boolean decodeNormals = Boolean.getBoolean("rgi.mips.decodeNormals");
        java.util.Map<Image, com.jme3.texture.Texture> images = new java.util.IdentityHashMap<>();
        scene.depthFirstTraversal(spatial -> {
            if (spatial instanceof com.jme3.scene.Geometry) {
                com.jme3.material.Material material = ((com.jme3.scene.Geometry) spatial).getMaterial();
                if (material != null) {
                    for (com.jme3.material.MatParam parameter : material.getParams()) {
                        if (parameter.getValue() instanceof com.jme3.texture.Texture2D
                                && (!decodeNormals || parameter.getName().equals("NormalMap"))) {
                            com.jme3.texture.Texture texture = (com.jme3.texture.Texture) parameter.getValue();
                            images.put(texture.getImage(), texture);
                        }
                    }
                }
            }
        });
        int checked = 0;
        int skipped = 0;
        int mismatched = 0;
        for (java.util.Map.Entry<Image, com.jme3.texture.Texture> entry : images.entrySet()) {
            Image source = entry.getKey();
            com.jme3.texture.Texture texture = entry.getValue();
            if (source == null || !source.hasMipmaps()
                    || (!source.getFormat().isCompressed() && source.getFormat() != Image.Format.RGBA8)) {
                skipped++;
                System.out.println("SCENE_MIP_SKIP key=" + texture.getKey()
                        + " format=" + (source == null ? "null" : source.getFormat()));
                continue;
            }
            renderer.setTexture(0, texture);
            glBindTexture(GL_TEXTURE_2D, source.getId());
            try (VulkanTextureData data = new VulkanTextureData(source, true)) {
                RGITexture uploaded = driver.createTexture(data,
                        renderer.isLinearizeSrgbImages() && source.getColorSpace() == ColorSpace.sRGB);
                try {
                    for (int level = 0; level < data.levels; level++) {
                        int width = Math.max(1, source.getWidth() >> level);
                        int height = Math.max(1, source.getHeight() >> level);
                        int size = source.getMipMapSizes()[level];
                        ByteBuffer pixels = BufferUtils.createByteBuffer(size);
                        byte[] reference = new byte[size];
                        try {
                            if (source.getFormat().isCompressed()) {
                                org.lwjgl.opengl.GL13.glGetCompressedTexImage(GL_TEXTURE_2D, level, pixels);
                            } else {
                                glGetTexImage(GL_TEXTURE_2D, level, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
                            }
                            if (glGetError() != GL_NO_ERROR) {
                                throw new IllegalStateException("GL scene mip readback failed");
                            }
                            pixels.get(reference);
                        } finally {
                            BufferUtils.destroyDirectBuffer(pixels);
                        }
                        byte[] actual = read(driver, uploaded, level, width, height, size);
                        byte[] expected = new byte[size];
                        ByteBuffer payload = data.bytes.duplicate();
                        payload.position(data.offsets[level]);
                        payload.get(expected);
                        boolean equal = java.util.Arrays.equals(reference, actual);
                        boolean sourceEqual = java.util.Arrays.equals(expected, actual);
                        checked++;
                        if (!equal || !sourceEqual) {
                            mismatched++;
                        }
                        System.out.println("SCENE_MIP key=" + texture.getKey() + " format=" + source.getFormat()
                                + " level=" + level + " bytes=" + size + " glVkExact=" + equal
                                + " sourceVkExact=" + sourceEqual);
                        if (decodeNormals && source.getColorSpace() == ColorSpace.Linear) {
                            ByteBuffer decoded = BufferUtils.createByteBuffer(width * height * 4);
                            byte[] glDecoded = new byte[decoded.capacity()];
                            try {
                                glGetTexImage(GL_TEXTURE_2D, level, GL_RGBA, GL_UNSIGNED_BYTE, decoded);
                                if (glGetError() != GL_NO_ERROR) {
                                    throw new IllegalStateException("GL normal decode readback failed");
                                }
                                decoded.get(glDecoded);
                            } finally {
                                BufferUtils.destroyDirectBuffer(decoded);
                            }
                            byte[] vkDecoded = readDecoded(driver, uploaded, level, width, height);
                            int changed = 0;
                            int maximum = 0;
                            for (int i = 0; i < glDecoded.length; i++) {
                                int delta = Math.abs((glDecoded[i] & 255) - (vkDecoded[i] & 255));
                                if (delta != 0) {
                                    changed++;
                                }
                                maximum = Math.max(maximum, delta);
                            }
                            System.out.println("NORMAL_DECODE key=" + texture.getKey() + " level=" + level
                                    + " changedChannels=" + changed + " max=" + maximum);
                        }
                    }
                } finally {
                    driver.RGIDestroyResource(uploaded);
                }
            }
        }
        System.out.println("SCENE_MIP_TOTAL images=" + images.size() + " checkedLevels=" + checked
                + " skippedImages=" + skipped + " mismatchedLevels=" + mismatched);
    }

    private static byte[] readDecoded(VulkanDrv driver, RGITexture source, int level, int width, int height)
            throws Exception {
        ByteBuffer zeros = BufferUtils.createByteBuffer(width * height * 4);
        RGITexture target = null;
        try (VulkanTextureData data = new VulkanTextureData(
                new Image(Image.Format.RGBA8, width, height, zeros, ColorSpace.Linear), false);
                MemoryStack stack = MemoryStack.stackPush()) {
            VkFormatProperties properties = VkFormatProperties.calloc(stack);
            vkGetPhysicalDeviceFormatProperties((VkPhysicalDevice) field(driver, "physical"),
                    (Integer) field(source, "format"), properties);
            if ((properties.optimalTilingFeatures() & VK_FORMAT_FEATURE_BLIT_SRC_BIT) == 0) {
                throw new UnsupportedOperationException("Normal texture format cannot be blitted for this diagnostic");
            }
            target = driver.createTexture(data, false);
            invoke(driver, "transition", source, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            invoke(driver, "transition", target, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            invoke(driver, "record");
            VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
            region.get(0).srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level).layerCount(1);
            region.get(0).dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.get(0).srcOffsets(1).set(width, height, 1);
            region.get(0).dstOffsets(1).set(width, height, 1);
            vkCmdBlitImage((VkCommandBuffer) field(driver, "commands"), (Long) field(source, "image"),
                    VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, (Long) field(target, "image"),
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region, VK_FILTER_NEAREST);
            return read(driver, target, 0, width, height, width * height * 4);
        } finally {
            if (target != null) {
                driver.RGIDestroyResource(target);
            }
            BufferUtils.destroyDirectBuffer(zeros);
        }
    }

    private static void readGlBlitMips(ByteBuffer base, Path output) throws Exception {
        int texture = glGenTextures();
        int source = glGenFramebuffers();
        int destination = glGenFramebuffers();
        boolean srgbEnabled = glIsEnabled(GL_FRAMEBUFFER_SRGB);
        try {
            glBindTexture(GL_TEXTURE_2D, texture);
            for (int level = 0; level < 7; level++) {
                int extent = Math.max(1, 64 >> level);
                glTexImage2D(GL_TEXTURE_2D, level, GL_SRGB8_ALPHA8, extent, extent,
                        0, GL_RGBA, GL_UNSIGNED_BYTE, level == 0 ? base : (ByteBuffer) null);
            }
            glEnable(GL_FRAMEBUFFER_SRGB);
            for (int level = 1; level < 7; level++) {
                int extent = 64 >> level;
                glBindFramebuffer(GL_READ_FRAMEBUFFER, source);
                glFramebufferTexture2D(GL_READ_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, level - 1);
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, destination);
                glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, level);
                if (glCheckFramebufferStatus(GL_READ_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE
                        || glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                    throw new IllegalStateException("Incomplete mip diagnostic framebuffer");
                }
                glBlitFramebuffer(0, 0, extent * 2, extent * 2, 0, 0, extent, extent,
                        GL_COLOR_BUFFER_BIT, GL_LINEAR);
                ByteBuffer pixels = BufferUtils.createByteBuffer(extent * extent * 4);
                glGetTexImage(GL_TEXTURE_2D, level, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
                byte[] data = new byte[pixels.remaining()];
                pixels.get(data);
                Files.write(output.resolve("gl-blit-true-" + level + ".rgba"), data);
            }
            int error = glGetError();
            if (error != GL_NO_ERROR) {
                throw new IllegalStateException("GL mip diagnostic error: " + error);
            }
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            if (!srgbEnabled) {
                glDisable(GL_FRAMEBUFFER_SRGB);
            }
            glDeleteFramebuffers(source);
            glDeleteFramebuffers(destination);
            glDeleteTextures(texture);
        }
    }

    private static byte[] read(VulkanDrv driver, RGITexture image, int level, int extent) throws Exception {
        return read(driver, image, level, extent, extent, extent * extent * 4);
    }

    private static byte[] read(VulkanDrv driver, RGITexture image, int level, int width, int height, int bytes) throws Exception {
        invoke(driver, "transition", image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        Object buffer = invoke(driver, "allocateBuffer", bytes, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        invoke(driver, "track", buffer);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            invoke(driver, "record");
            VkCommandBuffer commands = (VkCommandBuffer) field(driver, "commands");
            VkBufferImageCopy.Buffer copy = VkBufferImageCopy.calloc(1, stack);
            copy.get(0).imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level).layerCount(1);
            copy.get(0).imageExtent().set(width, height, 1);
            vkCmdCopyImageToBuffer(commands, (Long) field(image, "image"), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    (Long) field(buffer, "buffer"), copy);
            VkBufferMemoryBarrier.Buffer barrier = VkBufferMemoryBarrier.calloc(1, stack);
            barrier.get(0).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_HOST_READ_BIT)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .buffer((Long) field(buffer, "buffer")).offset(0).size(bytes);
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0, null, barrier, null);
            driver.RGIWaitResourceCommands();
            VkDevice device = (VkDevice) field(driver, "device");
            long memory = (Long) field(buffer, "memory");
            PointerBuffer pointer = stack.mallocPointer(1);
            int result = vkMapMemory(device, memory, 0, bytes, 0, pointer);
            if (result != VK_SUCCESS) {
                throw new IllegalStateException("Readback map failed: " + result);
            }
            try {
                byte[] data = new byte[bytes];
                MemoryUtil.memByteBuffer(pointer.get(0), bytes).get(data);
                return data;
            } finally {
                vkUnmapMemory(device, memory);
            }
        } finally {
            driver.RGIDestroyResource((com.jme3.renderer.rgi.RGIBuffer) buffer);
        }
    }

    private static Object field(Object owner, String name) throws Exception {
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(owner);
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static Object invoke(Object owner, String name, Object... args) throws Exception {
        for (Method method : owner.getClass().getDeclaredMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == args.length) {
                method.setAccessible(true);
                return method.invoke(owner, args);
            }
        }
        throw new NoSuchMethodException(name);
    }
}
