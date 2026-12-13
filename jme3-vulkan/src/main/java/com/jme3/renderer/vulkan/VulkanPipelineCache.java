/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.LongBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.CRC32C;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.Pointer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Device-thread cache shared by graphics and compute pipeline creation. Use a
 * trusted, local directory for opaque driver data, or null for memory only.
 * A failed import retries with an empty cache. If that also fails, Vulkan
 * accepts a null handle for normal pipeline creation.
 *
 * <pre>{@code
 * // 第一步：创建设备后读取兼容的驱动缓存。
 * VulkanPipelineCache cache = new VulkanPipelineCache(physical, device, directory);
 * try {
 *     // 第二步：创建管线时传入缓存，驱动自行决定复用哪些数据。
 *     int result = vkCreateGraphicsPipelines(device, cache.handle(), info, null, pipelines);
 *     check(result, "vkCreateGraphicsPipelines");
 * } finally {
 *     // 第三步：所有管线创建任务结束后，在销毁设备前关闭。设备丢失时跳过保存。
 *     cache.close(!deviceLost);
 * }
 * }</pre>
 */
final class VulkanPipelineCache implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(VulkanPipelineCache.class.getName());
    static final int MAX_BYTES = 64 * 1024 * 1024;
    private static final int HEADER_BYTES = 4 * Integer.BYTES + VK_UUID_SIZE;

    interface Native {
        long create(ByteBuffer initial);
        long read(long cache, ByteBuffer destination);
        void destroy(long cache);
    }

    private final Native api;
    private final Store store;
    private final boolean loaded;
    private long handle;

    VulkanPipelineCache(VkPhysicalDevice physical, VkDevice device, Path directory) {
        this(new DeviceApi(device), directory == null ? null : Store.forDevice(physical, directory));
    }

    VulkanPipelineCache(Native api, Store store) {
        this.api = api;
        this.store = store;
        handle = store == null ? VK_NULL_HANDLE : store.load(api);
        loaded = handle != VK_NULL_HANDLE;
        if (!loaded) {
            handle = api.create(null);
        }
    }

    long handle() {
        return handle;
    }

    /** True if creation succeeded with validated initial data. Hit counts are driver-private. */
    boolean loaded() {
        return loaded;
    }

    @Override
    public void close() {
        close(true);
    }

    void close(boolean save) {
        if (handle == VK_NULL_HANDLE) {
            return;
        }
        try {
            if (save && store != null) {
                store.save(api, handle);
            }
        } catch (IOException | RuntimeException failure) {
            LOGGER.log(Level.FINE, "Unable to save Vulkan pipeline cache", failure);
        } finally {
            api.destroy(handle);
            handle = VK_NULL_HANDLE;
        }
    }

    private static final class DeviceApi implements Native {
        private final VkDevice device;

        DeviceApi(VkDevice device) {
            this.device = device;
        }

        @Override
        public long create(ByteBuffer initial) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkPipelineCacheCreateInfo info = VkPipelineCacheCreateInfo.calloc(stack)
                        .sType$Default().pInitialData(initial);
                LongBuffer result = stack.mallocLong(1);
                int status = vkCreatePipelineCache(device, info, null, result);
                if (status != VK_SUCCESS) {
                    LOGGER.log(Level.FINE, "vkCreatePipelineCache failed with status {0}", status);
                    return VK_NULL_HANDLE;
                }
                return result.get(0);
            }
        }

        @Override
        public long read(long cache, ByteBuffer destination) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer size = stack.pointers(destination == null ? 0L : destination.remaining());
                int status = vkGetPipelineCacheData(device, cache, size, destination);
                return status == VK_SUCCESS ? size.get(0) : 0;
            }
        }

        @Override
        public void destroy(long cache) {
            vkDestroyPipelineCache(device, cache, null);
        }
    }

    static final class Store {
        private static final int MAGIC = 0x314B564A; // JVK1 in little endian
        // Magic, driver version, device/ABI identity, payload size and CRC32C.
        private static final int PREFIX_BYTES = 4 * Integer.BYTES + 2 * Long.BYTES;
        private final int driver;
        private final ByteBuffer header;
        private final UUID identity;
        final Path file;

        static Store forDevice(VkPhysicalDevice physical, Path directory) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.malloc(stack);
                vkGetPhysicalDeviceProperties(physical, properties);
                byte[] uuid = new byte[VK_UUID_SIZE];
                properties.pipelineCacheUUID().get(uuid);
                return new Store(directory, properties.vendorID(), properties.deviceID(),
                        properties.driverVersion(), uuid);
            } catch (RuntimeException failure) {
                LOGGER.log(Level.FINE, "Unable to select Vulkan pipeline cache file", failure);
                return null;
            }
        }

        Store(Path directory, int vendor, int device, int driver, byte[] uuid) {
            this.driver = driver;
            // VkPipelineCacheHeaderVersionOne is always serialized little endian.
            header = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(HEADER_BYTES).putInt(VK_PIPELINE_CACHE_HEADER_VERSION_ONE)
                    .putInt(vendor).putInt(device).put(uuid).flip();
            String abi = System.getProperty("os.name") + "/" + System.getProperty("os.arch")
                    + "/" + Pointer.POINTER_SIZE + "/" + ByteOrder.nativeOrder();
            byte[] platform = abi.getBytes(StandardCharsets.UTF_8);
            ByteBuffer key = ByteBuffer.allocate(HEADER_BYTES + 8 + platform.length)
                    .putInt(MAGIC).putInt(driver).put(header.duplicate()).put(platform);
            identity = UUID.nameUUIDFromBytes(key.array());
            file = directory.resolve("jme-" + identity + ".vkcache");
        }

        long load(Native api) {
            ByteBuffer data = null;
            try {
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    return VK_NULL_HANDLE;
                }
                try (FileChannel input = FileChannel.open(file, StandardOpenOption.READ,
                        LinkOption.NOFOLLOW_LINKS)) {
                    long length = input.size() - PREFIX_BYTES;
                    ByteBuffer prefix = ByteBuffer.allocate(PREFIX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
                    if (!readFully(input, prefix) || prefix.getInt() != MAGIC || prefix.getInt() != driver
                            || prefix.getLong() != identity.getMostSignificantBits()
                            || prefix.getLong() != identity.getLeastSignificantBits()
                            || prefix.getInt() != length) {
                        return VK_NULL_HANDLE;
                    }
                    data = allocate(length);
                    if (data == null || !readFully(input, data) || !matchesHeader(data)
                            || prefix.getInt() != checksum(data)) {
                        return VK_NULL_HANDLE;
                    }
                }
                return api.create(data);
            } catch (IOException | RuntimeException failure) {
                LOGGER.log(Level.FINE, "Unable to load Vulkan pipeline cache", failure);
                return VK_NULL_HANDLE;
            } finally {
                MemoryUtil.memFree(data);
            }
        }

        private void save(Native api, long handle) throws IOException {
            long length = api.read(handle, null);
            ByteBuffer data = allocate(length);
            if (data == null) {
                return;
            }
            try {
                // Preserve the last good file on VK_INCOMPLETE or a changed size.
                if (api.read(handle, data) != length || !matchesHeader(data)) {
                    return;
                }
                ByteBuffer prefix = ByteBuffer.allocate(PREFIX_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(MAGIC).putInt(driver)
                        .putLong(identity.getMostSignificantBits()).putLong(identity.getLeastSignificantBits())
                        .putInt(data.remaining()).putInt(checksum(data)).flip();
                Path directory = Files.createDirectories(file.toAbsolutePath().getParent());
                Path temporary = Files.createTempFile(directory, "jme-pipeline-", ".tmp");
                try {
                    try (FileChannel output = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                        ByteBuffer[] buffers = {prefix, data};
                        while (data.hasRemaining()) {
                            if (output.write(buffers) == 0) {
                                throw new IOException("Incomplete Vulkan pipeline cache write");
                            }
                        }
                        output.force(true);
                    }
                    Files.move(temporary, file,
                            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temporary);
                }
            } finally {
                MemoryUtil.memFree(data);
            }
        }

        private static ByteBuffer allocate(long length) {
            if (length < HEADER_BYTES || length > MAX_BYTES) {
                return null;
            }
            try {
                return MemoryUtil.memAlloc((int) length);
            } catch (OutOfMemoryError failure) {
                // Cache persistence is optional even under native memory pressure.
                return null;
            }
        }

        private static boolean readFully(FileChannel channel, ByteBuffer buffer) throws IOException {
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) <= 0) {
                    return false;
                }
            }
            buffer.flip();
            return true;
        }

        private boolean matchesHeader(ByteBuffer data) {
            return header.equals(data.duplicate().limit(HEADER_BYTES));
        }

        private static int checksum(ByteBuffer data) {
            CRC32C crc = new CRC32C();
            crc.update(data.duplicate());
            return (int) crc.getValue();
        }
    }
}
