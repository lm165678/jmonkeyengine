/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.VulkanNativeCompute.Image;
import java.lang.ref.Reference;
import java.nio.ByteBuffer;
import java.util.StringJoiner;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;
import org.lwjgl.system.SharedLibrary;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import static org.lwjgl.system.MemoryUtil.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Device-thread binding to the Win64 AMD FSR SDK 2.4 loader. Sizes and field
 * offsets follow ffx_api.h, ffx_api_types.h, vk/ffx_api_vk.h and ffx_upscale.h.
 * The caller owns the library and keeps it loaded until GPU retirement. Creation
 * may reject a 3.x-only provider. A dispatch error must abort the recording.
 */
final class Fsr4Api implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(Fsr4Api.class.getName());
    private static final long GET_VERSIONS = 4;
    private static final long OVERRIDE_VERSION = 5;
    private static final long GET_PROVIDER_VERSION = 6;
    private static final long BACKEND_VK = 0x01000003;
    private static final long CREATE_UPSCALE = 0x10000;
    private static final long DISPATCH_UPSCALE = 0x10001;
    private static final long UPSCALE_VERSION = 0x1000b;
    private static final int SDK_VERSION = (4 << 22) | (1 << 12) | 2;
    private static final int HDR = 1;
    private static final int INVERTED_DEPTH = 1 << 3;
    private static final int AUTO_EXPOSURE = 1 << 5;
    private static final int TEXTURE_2D = 2;
    private static final int USAGE_UAV = 2;
    private static final int USAGE_DEPTH_TARGET = 4;
    private static final int STATE_UNORDERED_ACCESS = 2;
    private static final int STATE_COMPUTE_READ = 4;
    private static final Pattern VERSION_NAME = Pattern.compile(
            "(?<![\\d.])(\\d{1,4})\\.(\\d{1,4})\\.(\\d{1,4})(?![\\d.])");

    // ffxContext*, ffxCreateContextDescUpscale, ffxCreateBackendVKDesc,
    // ffxOverrideVersion and ffxCreateContextDescUpscaleVersion live together.
    private static final int CREATE = 8;
    private static final int BACKEND = CREATE + 48;
    private static final int OVERRIDE = BACKEND + 40;
    private static final int VERSION = OVERRIDE + 24;
    private final SharedLibrary library;
    private final VkDevice device;
    private final int width;
    private final int height;
    private final int outputWidth;
    private final int outputHeight;
    private final boolean inverted;
    private final long destroy;
    private final long dispatch;
    private final long context;
    private String version;
    private boolean closed;

    private Fsr4Api(SharedLibrary library, VkDevice device, int width, int height,
            int outputWidth, int outputHeight, boolean inverted) {
        this.library = library;
        this.device = device;
        this.width = width;
        this.height = height;
        this.outputWidth = outputWidth;
        this.outputHeight = outputHeight;
        this.inverted = inverted;
        destroy = function(library, "ffxDestroyContext");
        dispatch = function(library, "ffxDispatch");
        context = nmemCallocChecked(1, VERSION + 24);
    }

    private static void requireDevice(VkDevice device) {
        if (Platform.get() != Platform.WINDOWS || Platform.getArchitecture() != Platform.Architecture.X64) {
            throw new UnsupportedOperationException("The packaged FSR4 Vulkan loader requires Windows x64");
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.malloc(stack);
            vkGetPhysicalDeviceProperties(device.getPhysicalDevice(), properties);
            if (properties.vendorID() != 0x1002) {
                throw new UnsupportedOperationException("FSR4 requires a supported AMD GPU, found "
                        + properties.deviceNameString());
            }
            if (!device.getCapabilitiesInstance().Vulkan12 || !device.getCapabilities().Vulkan12
                    || device.getCapabilities().vkGetDeviceProcAddr == NULL) {
                throw new UnsupportedOperationException("FSR4 requires a Vulkan 1.2+ instance and device on "
                        + properties.deviceNameString());
            }
        }
    }

    /** Explicit FSR4 capability probe. No context allocation or command recording. */
    static void requireSupported(VkDevice device) {
        requireDevice(device);
        SharedLibrary library = Fsr4Library.load();
        function(library, "ffxCreateContext");
        function(library, "ffxDestroyContext");
        function(library, "ffxDispatch");
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long vk = stack.nmalloc(8, 24);
            putDeviceContext(vk, device);
            selectProvider(stack, function(library, "ffxQuery"), vk);
        }
    }

    static Fsr4Api create(SharedLibrary library, VkDevice device, int width, int height,
            int outputWidth, int outputHeight, boolean inverted) {
        requireDevice(device);
        if (width <= 0 || height <= 0 || outputWidth < width || outputHeight < height) {
            throw new IllegalArgumentException("Invalid FSR4 render or output dimensions");
        }
        Fsr4Api api = new Fsr4Api(library, device, width, height, outputWidth, outputHeight, inverted);
        try {
            api.initialize();
            return api;
        } catch (RuntimeException | Error failure) {
            api.close();
            throw failure;
        }
    }

    private static long function(SharedLibrary library, String name) {
        long address = library.getFunctionAddress(name);
        if (address == NULL) {
            throw new UnsupportedOperationException("AMD FSR4 Vulkan loader does not export " + name);
        }
        return address;
    }

    private static void putDeviceContext(long vk, VkDevice device) {
        memPutAddress(vk, device.address());
        memPutAddress(vk + 8, device.getPhysicalDevice().address());
        memPutAddress(vk + 16, device.getCapabilities().vkGetDeviceProcAddr);
    }

    private void initialize() {
        long query = function(library, "ffxQuery");
        long create = function(library, "ffxCreateContext");
        long vk = context + BACKEND + 16;
        putDeviceContext(vk, device);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long selected = selectProvider(stack, query, vk);
            long desc = context + CREATE;
            memPutLong(desc, CREATE_UPSCALE);
            memPutAddress(desc + 8, context + BACKEND);
            memPutInt(desc + 16, HDR | AUTO_EXPOSURE | (inverted ? INVERTED_DEPTH : 0));
            memPutInt(desc + 20, width);
            memPutInt(desc + 24, height);
            memPutInt(desc + 28, outputWidth);
            memPutInt(desc + 32, outputHeight);
            memPutLong(context + BACKEND, BACKEND_VK);
            memPutAddress(context + BACKEND + 8, context + OVERRIDE);
            memPutLong(context + OVERRIDE, OVERRIDE_VERSION);
            memPutAddress(context + OVERRIDE + 8, context + VERSION);
            memPutLong(context + OVERRIDE + 16, selected);
            memPutLong(context + VERSION, UPSCALE_VERSION);
            memPutInt(context + VERSION + 16, SDK_VERSION);
            check("ffxCreateContext", JNI.invokePPPI(context, desc, NULL, create));
            if (memGetAddress(context) == NULL) {
                throw new UnsupportedOperationException("ffxCreateContext returned an empty FSR4 context");
            }
            long actual = stack.ncalloc(8, 1, 32);
            memPutLong(actual, GET_PROVIDER_VERSION);
            check("ffxQuery(provider)", JNI.invokePPI(context, actual, query));
            version = memUTF8Safe(memGetAddress(actual + 24));
            if (memGetLong(actual + 16) != selected || mlVersion(version) < 0) {
                throw new UnsupportedOperationException("Requested FSR4 provider was not selected, got " + version);
            }
        }
    }

    private static void check(String operation, int code) {
        if (code != 0) {
            throw new UnsupportedOperationException(operation + " failed for FSR4 Vulkan, AMD status " + code);
        }
    }

    // Returned IDs are opaque. The SDK displays names such as "FSR 4.1.2 *"
    // for driver providers and may overwrite their backing strings on re-query.
    static int mlVersion(String name) {
        if (name != null) {
            Matcher match = VERSION_NAME.matcher(name);
            if (match.find() && "4".equals(match.group(1))) {
                return Integer.parseInt(match.group(2)) * 10000 + Integer.parseInt(match.group(3));
            }
        }
        return -1;
    }

    private static long selectProvider(MemoryStack stack, long query, long vk) {
        long desc = stack.ncalloc(8, 1, 56);
        long count = stack.ncalloc(8, 1, 8);
        memPutLong(desc, GET_VERSIONS);
        memPutLong(desc + 16, CREATE_UPSCALE);
        memPutAddress(desc + 24, vk);
        memPutAddress(desc + 32, count);
        check("ffxQuery(provider count)", JNI.invokePPI(NULL, desc, query));
        long capacity = memGetLong(count);
        if (capacity < 1 || capacity > 256) {
            throw new UnsupportedOperationException("Unexpected AMD Vulkan provider count for FSR4: " + capacity);
        }
        long ids = stack.ncalloc(8, (int) capacity, 8);
        long names = stack.ncalloc(8, (int) capacity, 8);
        memPutAddress(desc + 40, ids);
        memPutAddress(desc + 48, names);
        check("ffxQuery(providers)", JNI.invokePPI(NULL, desc, query));
        long size = memGetLong(count);
        if (size < 1 || size > capacity) {
            throw new UnsupportedOperationException("AMD Vulkan provider list changed while querying FSR4");
        }
        int bestVersion = -1;
        long bestId = 0;
        StringJoiner offered = new StringJoiner(", ");
        for (int i = 0; i < size; i++) {
            String name = memUTF8Safe(memGetAddress(names + 8L * i));
            offered.add(name);
            int candidate = mlVersion(name);
            long id = memGetLong(ids + 8L * i);
            if (id != 0 && candidate > bestVersion) {
                bestVersion = candidate;
                bestId = id;
            }
        }
        if (bestId == 0) {
            throw new UnsupportedOperationException("No FSR4 ML provider available. AMD Vulkan offered " + offered);
        }
        return bestId;
    }

    public String version() {
        return version;
    }

    /**
     * Record a linear HDR frame. The caller supplies jitter in pixels, velocity
     * scales converting current-to-previous motion to pixels, and physical
     * camera clip distances in ascending order, including for reverse Z.
     */
    void dispatch(VkCommandBuffer commands, Image[] inputs, Image output, float jitterX, float jitterY,
            float scaleX, float scaleY, float deltaMs, float near, float far, float fovRadians,
            float sharpness, boolean reset) {
        if (closed || commands.getDevice() != device) {
            throw new IllegalStateException("Inactive FSR4 context or wrong Vulkan device");
        }
        if (inputs.length < 3 || inputs.length > 5 || inputs[0] == null || inputs[1] == null || inputs[2] == null
                || output.width != outputWidth || output.height != outputHeight) {
            throw new IllegalArgumentException("FSR4 requires color, depth, motion and a matching output");
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // ffxDispatchDescUpscale contains seven inline 48-byte FfxApiResources.
            // The exposure slot at 168 stays zero because auto exposure is enabled.
            ByteBuffer desc = stack.calloc(432);
            desc.putLong(0, DISPATCH_UPSCALE);
            desc.putLong(16, commands.address());
            for (int i = 0; i < inputs.length; i++) {
                Image image = inputs[i];
                if (image != null) {
                    if (image.width != width || image.height != height) {
                        throw new IllegalArgumentException("FSR4 input size mismatch at " + i);
                    }
                    resource(desc, 24 + (i < 3 ? i : i + 1) * 48, image, false);
                }
            }
            resource(desc, 312, output, true);
            desc.putFloat(360, jitterX);
            desc.putFloat(364, jitterY);
            desc.putFloat(368, scaleX);
            desc.putFloat(372, scaleY);
            desc.putInt(376, width);
            desc.putInt(380, height);
            desc.putInt(384, outputWidth);
            desc.putInt(388, outputHeight);
            desc.put(392, (byte) (sharpness > 0 ? 1 : 0));
            desc.putFloat(396, sharpness);
            desc.putFloat(400, deltaMs);
            desc.putFloat(404, 1f); // preExposure
            desc.put(408, (byte) (reset ? 1 : 0));
            desc.putFloat(412, inverted ? far : near);
            desc.putFloat(416, inverted ? near : far);
            desc.putFloat(420, fovRadians);
            desc.putFloat(424, 1f); // meters per scene unit
            int code = JNI.invokePPI(context, memAddress(desc), dispatch);
            if (code != 0) {
                throw new IllegalStateException("FSR4 " + version + " ffxDispatch failed, AMD status " + code);
            }
        }
    }

    // Write a Win64 FfxApiResource into a zero-filled dispatch structure.
    static void resource(ByteBuffer desc, int offset, Image image, boolean output) {
        int usage = (image.usage & VK_IMAGE_USAGE_STORAGE_BIT) != 0 ? USAGE_UAV : 0;
        if (image.format == VK_FORMAT_D16_UNORM || image.format == VK_FORMAT_D32_SFLOAT
                || image.format == VK_FORMAT_X8_D24_UNORM_PACK32) {
            usage |= USAGE_DEPTH_TARGET;
        }
        desc.putLong(offset, image.image);
        desc.putInt(offset + 8, TEXTURE_2D);
        desc.putInt(offset + 12, surfaceFormat(image.format));
        desc.putInt(offset + 16, image.width);
        desc.putInt(offset + 20, image.height);
        desc.putInt(offset + 24, 1); // array layers
        desc.putInt(offset + 28, 1); // mip levels
        desc.putInt(offset + 36, usage);
        desc.putInt(offset + 40, output ? STATE_UNORDERED_ACCESS : STATE_COMPUTE_READ);
    }

    // ffxApiGetSurfaceFormatVK for the formats admitted by the image bridge.
    // Packed depth/stencil needs a separate sampling view and is rejected.
    private static int surfaceFormat(int format) {
        switch (format) {
            case VK_FORMAT_R32G32B32A32_SFLOAT:
                return 3;
            case VK_FORMAT_R16G16B16A16_SFLOAT:
                return 4;
            case VK_FORMAT_R32G32_SFLOAT:
                return 6;
            case VK_FORMAT_X8_D24_UNORM_PACK32:
                return 8;
            case VK_FORMAT_R8G8B8A8_UNORM:
                return 10;
            case VK_FORMAT_B10G11R11_UFLOAT_PACK32:
                return 16;
            case VK_FORMAT_R16G16_SFLOAT:
                return 18;
            case VK_FORMAT_R16_SFLOAT:
                return 21;
            case VK_FORMAT_D16_UNORM:
            case VK_FORMAT_R16_UNORM:
                return 23;
            case VK_FORMAT_R8_UNORM:
                return 25;
            case VK_FORMAT_R8G8_UNORM:
                return 26;
            case VK_FORMAT_R32_SFLOAT:
            case VK_FORMAT_D32_SFLOAT:
                return 28;
            default:
                throw new IllegalArgumentException("Unsupported FSR4 VkFormat " + format);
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
                int result = JNI.invokePPI(context, NULL, destroy);
                if (result != 0) {
                    LOG.warning("ffxDestroyContext failed, AMD status " + result);
                }
            }
        } catch (RuntimeException | LinkageError failure) {
            LOG.warning("Failed to release FSR4 Vulkan context: " + failure);
        } finally {
            nmemFree(context);
            Reference.reachabilityFence(library);
        }
    }
}
