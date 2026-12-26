/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.vulkan.VulkanNativeCompute.Image;
import java.nio.ByteBuffer;
import java.util.logging.Logger;
import org.lwjgl.system.Callback;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFormatProperties2;
import org.lwjgl.vulkan.VkFormatProperties3;
import static org.lwjgl.system.MemoryUtil.*;
import static org.lwjgl.system.Pointer.POINTER_SIZE;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceFormatProperties2;
import static org.lwjgl.vulkan.VK13.*;

/**
 * Manual SDR interpolation on one Vulkan device thread. Prepare consumes the
 * render-resolution depth and velocity while their graph resources are live.
 * The later present callback dispatches against the display-resolution images
 * on the same queue. The caller owns all images and retires this context only
 * after all commands referencing it complete.
 *
 * Sizes and offsets match FidelityFX SDK 1.1.4 ffx_framegeneration.h,
 * ffx_api_types.h and vk/ffx_api_vk.h on the bundled 64-bit platforms.
 */
final class Fsr3FrameApi implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(Fsr3FrameApi.class.getName());
    private static final long CREATE = 0x20001;
    private static final long CONFIGURE = 0x20002;
    private static final long INTERPOLATE = 0x20003;
    private static final long PREPARE = 0x20004;
    private static final long CAMERA_INFO = 0x2000a;
    private static final long BACKEND_VK = 3;
    private static final long PROVIDER_VERSION = 6;
    private static final int DEPTH_INVERTED = 1 << 3;
    private static final int NO_SWAPCHAIN_CONTEXT_NOTIFY = 1 << 3;
    private static final int RGBA8_UNORM = 10;
    private static final int RG16_FLOAT = 18;
    private static final int R32_FLOAT = 28;
    private static final int TEXTURE_2D = 2;
    private static final int USAGE_UAV = 2;
    private static final int STATE_UNORDERED_ACCESS = 2;
    private static final int STATE_COMPUTE_READ = 4;

    private final VkDevice device;
    private final Fsr3FrameLibrary api;
    private final int width;
    private final int height;
    private final int outputWidth;
    private final int outputHeight;
    private final boolean inverted;
    private final Vector3f axis = new Vector3f();
    private final long context;
    private long resolver;
    private boolean closed;
    private boolean prepared;
    private boolean resetHistory;
    private boolean history;
    private long lastFrame;

    private Fsr3FrameApi(VkDevice device, int width, int height, int outputWidth, int outputHeight,
            boolean inverted, Fsr3FrameLibrary api) {
        this.device = device;
        this.width = width;
        this.height = height;
        this.outputWidth = outputWidth;
        this.outputHeight = outputHeight;
        this.inverted = inverted;
        this.api = api;
        context = nmemCallocChecked(1, POINTER_SIZE);
    }

    static Fsr3FrameLibrary requireSupported(VkDevice device) {
        if (!device.getCapabilitiesInstance().Vulkan13 || !device.getCapabilities().Vulkan13
                || device.getCapabilities().vkGetBufferMemoryRequirements2 == NULL
                || device.getCapabilities().vkGetDeviceProcAddr == NULL) {
            throw new UnsupportedOperationException("FSR3 Frame Generation needs a Vulkan 1.3+ instance and device");
        }
        // 1.1.4 uses formatless storage reads/writes. Check the per-format feature
        // bits promoted to core in 1.3 rather than assuming device-wide flags.
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFormatProperties3 flags = VkFormatProperties3.calloc(stack).sType$Default();
            VkFormatProperties2 props = VkFormatProperties2.calloc(stack).sType$Default().pNext(flags);
            vkGetPhysicalDeviceFormatProperties2(device.getPhysicalDevice(), VK_FORMAT_R8G8B8A8_UNORM, props);
            long required = VK_FORMAT_FEATURE_2_STORAGE_IMAGE_BIT | VK_FORMAT_FEATURE_2_SAMPLED_IMAGE_BIT
                    | VK_FORMAT_FEATURE_2_STORAGE_READ_WITHOUT_FORMAT_BIT
                    | VK_FORMAT_FEATURE_2_STORAGE_WRITE_WITHOUT_FORMAT_BIT;
            if ((flags.optimalTilingFeatures() & required) != required) {
                throw new UnsupportedOperationException("FSR3 Frame Generation requires RGBA8 storage reads/writes");
            }
        }
        return Fsr3FrameLibrary.load(device);
    }

    static Fsr3FrameApi create(VkDevice device, int width, int height, int outputWidth, int outputHeight,
            boolean inverted) {
        if (width < 1 || height < 1 || width > outputWidth || height > outputHeight) {
            throw new IllegalArgumentException("Invalid FSR3 Frame Generation dimensions");
        }
        Fsr3FrameApi frames = new Fsr3FrameApi(device, width, height, outputWidth, outputHeight,
                inverted, requireSupported(device));
        try {
            frames.initialize();
            return frames;
        } catch (RuntimeException | Error problem) {
            frames.close();
            throw problem;
        }
    }

    private void initialize() {
        resolver = Fsr3FrameLibrary.createResolver(device);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long backend = stack.ncalloc(8, 1, 40);
            memPutLong(backend, BACKEND_VK);
            memPutAddress(backend + 16, device.address());
            memPutAddress(backend + 24, device.getPhysicalDevice().address());
            memPutAddress(backend + 32, resolver);
            long desc = stack.ncalloc(8, 1, 40);
            memPutLong(desc, CREATE);
            memPutAddress(desc + 8, backend);
            memPutInt(desc + 16, inverted ? DEPTH_INVERTED : 0);
            memPutInt(desc + 20, outputWidth);
            memPutInt(desc + 24, outputHeight);
            memPutInt(desc + 28, width);
            memPutInt(desc + 32, height);
            memPutInt(desc + 36, RGBA8_UNORM);
            // The 1.1.4 backend uses a shared VkDeviceContext during creation.
            synchronized (api) {
                check("create", JNI.invokePPPI(context, desc, NULL, api.create));
            }
            if (memGetAddress(context) == NULL) {
                throw new UnsupportedOperationException("FidelityFX returned an empty frame generation context");
            }
            long version = stack.ncalloc(8, 1, 32);
            memPutLong(version, PROVIDER_VERSION);
            check("provider query", JNI.invokePPI(context, version, api.query));
            String name = memUTF8Safe(memGetAddress(version + 24));
            LOG.fine("AMD Frame Interpolation provider " + name);
        }
    }

    private static void check(String operation, int code) {
        if (code != 0) {
            throw new IllegalStateException("FSR3 Frame Generation " + operation + " failed with AMD status " + code);
        }
    }

    private void requireActive(VkCommandBuffer commands) {
        if (closed || commands.getDevice() != device) {
            throw new IllegalStateException("Inactive FSR3 Frame Generation context or wrong Vulkan device");
        }
    }

    static void checkInputs(Image depth, Image velocity, int width, int height) {
        if (depth == null || velocity == null || depth.image == NULL || velocity.image == NULL
                || depth.image == velocity.image || depth.width != width || depth.height != height
                || velocity.width != width || velocity.height != height
                || depth.format != VK_FORMAT_R32_SFLOAT || velocity.format != VK_FORMAT_R16G16_SFLOAT
                || (depth.usage & velocity.usage & VK_IMAGE_USAGE_SAMPLED_BIT) == 0) {
            throw new IllegalArgumentException("Expected sampled R32F depth and RG16F motion at render resolution");
        }
    }

    // Each zero-filled FfxApiResource takes 48 bytes and refers to a single image and mip level.
    private static void image(ByteBuffer desc, int offset, long image, int format, int width, int height,
            boolean storage, boolean output) {
        desc.putLong(offset, image);
        desc.putInt(offset + 8, TEXTURE_2D);
        desc.putInt(offset + 12, format);
        desc.putInt(offset + 16, width);
        desc.putInt(offset + 20, height);
        desc.putInt(offset + 24, 1);
        desc.putInt(offset + 28, 1);
        desc.putInt(offset + 36, storage ? USAGE_UAV : 0);
        desc.putInt(offset + 40, output ? STATE_UNORDERED_ACCESS : STATE_COMPUTE_READ);
    }

    static void configuration(ByteBuffer desc, int width, int height, long hudless, long id) {
        desc.putLong(0, CONFIGURE);
        desc.put(56, (byte) 1); // frameGenerationEnabled, no async or AMD swapchain
        if (hudless != NULL) {
            image(desc, 64, hudless, RGBA8_UNORM, width, height, false, false);
        }
        desc.putInt(112, NO_SWAPCHAIN_CONTEXT_NOTIFY);
        desc.putInt(128, width);
        desc.putInt(132, height);
        desc.putLong(136, id);
    }

    private static void xyz(ByteBuffer desc, int offset, Vector3f value) {
        desc.putFloat(offset, value.x);
        desc.putFloat(offset + 4, value.y);
        desc.putFloat(offset + 8, value.z);
    }

    static void cameraInfo(ByteBuffer info, Camera camera, Vector3f axis) {
        info.putLong(0, CAMERA_INFO);
        if (camera == null) {
            info.putFloat(32, 1f);
            info.putFloat(40, 1f);
            info.putFloat(60, -1f);
            return;
        }
        xyz(info, 16, camera.getLocation());
        xyz(info, 28, camera.getUp(axis));
        xyz(info, 40, camera.getLeft(axis).negateLocal());
        xyz(info, 52, camera.getDirection(axis));
    }

    void prepare(VkCommandBuffer commands, Image depth, Image velocity, float jitterX, float jitterY,
            float scaleX, float scaleY, float deltaMs, float near, float far, float fovRadians, boolean reset,
            long frameId) {
        prepare(commands, depth, velocity, jitterX, jitterY, scaleX, scaleY, deltaMs, near, far,
                fovRadians, reset, frameId, null, NULL);
    }

    /** Prepare using normal camera distances. The HUD-less image must stay live through interpolate. */
    void prepare(VkCommandBuffer commands, Image depth, Image velocity, float jitterX, float jitterY,
            float scaleX, float scaleY, float deltaMs, float near, float far, float fovRadians, boolean reset,
            long frameId, Camera camera, long rgba8Hudless) {
        requireActive(commands);
        checkInputs(depth, velocity, width, height);
        if (!Float.isFinite(jitterX) || !Float.isFinite(jitterY) || !Float.isFinite(scaleX)
                || !Float.isFinite(scaleY) || scaleX == 0f || scaleY == 0f
                || !Float.isFinite(deltaMs) || deltaMs < 0f || !(near > 0f && far > near)
                || !Float.isFinite(far) || !(fovRadians > 0f && fovRadians < Math.PI)) {
            throw new IllegalArgumentException("Invalid FSR3 frame motion, timing or camera parameters");
        }
        resetHistory = reset || !history || prepared || frameId != lastFrame + 1;
        prepared = false;
        history = false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer config = stack.calloc(144);
            configuration(config, outputWidth, outputHeight, rgba8Hudless, frameId);
            check("configure", JNI.invokePPI(context, memAddress(config), api.configure));
            ByteBuffer info = stack.calloc(64);
            cameraInfo(info, camera, axis);
            ByteBuffer desc = stack.calloc(184);
            desc.putLong(0, PREPARE);
            desc.putLong(8, memAddress(info));
            desc.putLong(16, frameId);
            desc.putLong(32, commands.address());
            desc.putInt(40, width);
            desc.putInt(44, height);
            desc.putFloat(48, jitterX);
            desc.putFloat(52, jitterY);
            desc.putFloat(56, scaleX);
            desc.putFloat(60, scaleY);
            desc.putFloat(64, deltaMs);
            desc.putFloat(72, inverted ? far : near);
            desc.putFloat(76, inverted ? near : far);
            desc.putFloat(80, fovRadians);
            desc.putFloat(84, 1f);
            image(desc, 88, depth.image, R32_FLOAT, width, height,
                    (depth.usage & VK_IMAGE_USAGE_STORAGE_BIT) != 0, false);
            image(desc, 136, velocity.image, RG16_FLOAT, width, height,
                    (velocity.usage & VK_IMAGE_USAGE_STORAGE_BIT) != 0, false);
            check("prepare", JNI.invokePPI(context, memAddress(desc), api.dispatch));
            lastFrame = frameId;
            prepared = true;
        }
    }

    static void interpolation(ByteBuffer desc, long commands, long color, long output, int width, int height,
            boolean reset, long frameId) {
        desc.putLong(0, INTERPOLATE);
        desc.putLong(16, commands);
        image(desc, 24, color, RGBA8_UNORM, width, height, false, false);
        image(desc, 72, output, RGBA8_UNORM, width, height, true, true);
        desc.putInt(264, 1); // one generated frame
        desc.put(268, (byte) (reset ? 1 : 0));
        desc.putInt(272, 0); // SDR sRGB transfer
        desc.putFloat(280, 100f);
        desc.putInt(292, width);
        desc.putInt(296, height);
        desc.putLong(304, frameId);
    }

    void interpolate(VkCommandBuffer commands, long rgba8Color, long rgba8Output, boolean reset, long frameId) {
        requireActive(commands);
        if (!prepared || lastFrame != frameId) {
            throw new IllegalStateException("Missing FSR3 preparation for frame " + frameId);
        }
        if (rgba8Color == NULL || rgba8Output == NULL || rgba8Color == rgba8Output) {
            throw new IllegalArgumentException("FSR3 interpolation requires distinct color and output images");
        }
        prepared = false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(312);
            interpolation(desc, commands.address(), rgba8Color, rgba8Output, outputWidth, outputHeight,
                    reset || resetHistory, frameId);
            check("interpolate", JNI.invokePPI(context, memAddress(desc), api.dispatch));
            history = true;
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            if (memGetAddress(context) != NULL) {
                int result = JNI.invokePPI(context, NULL, api.destroy);
                if (result != 0) {
                    LOG.warning("FSR3 Frame Generation context destruction returned AMD status " + result);
                }
            }
        } finally {
            nmemFree(context);
            if (resolver != NULL) {
                Callback.free(resolver);
            }
        }
    }
}
