/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.renderer.vulkan.VulkanPipelineCache.Store;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.stream.Stream;
import java.util.zip.CRC32C;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class VulkanPipelineCacheTest {
    private static final int VENDOR = 0x1234;
    private static final int DEVICE = 0x5678;
    private static final int DRIVER = 0x89abcdef;
    private static final byte[] UUID = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};

    @TempDir
    Path directory;

    private static final class Driver implements VulkanPipelineCache.Native {
        final byte[] snapshot = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(32).putInt(1).putInt(VENDOR).putInt(DEVICE).put(UUID).putLong(123).array();
        byte[] initial;
        boolean rejectInitial;
        boolean rejectEmpty;
        long size = snapshot.length;
        int written = snapshot.length;
        int creates;
        int reads;
        int destroys;

        @Override
        public long create(ByteBuffer data) {
            creates++;
            if (data == null) {
                return rejectEmpty ? 0 : 42;
            }
            assertTrue(data.isDirect());
            initial = new byte[data.remaining()];
            data.duplicate().get(initial);
            return rejectInitial ? 0 : 42;
        }

        @Override
        public long read(long cache, ByteBuffer destination) {
            assertEquals(42, cache);
            reads++;
            if (destination == null) {
                return size;
            }
            destination.duplicate().put(snapshot);
            return written;
        }

        @Override
        public void destroy(long cache) {
            assertEquals(42, cache);
            destroys++;
        }
    }

    private Store store() {
        return new Store(directory, VENDOR, DEVICE, DRIVER, UUID);
    }

    private void assertIgnored() {
        Driver driver = new Driver();
        VulkanPipelineCache cache = new VulkanPipelineCache(driver, store());
        assertFalse(cache.loaded());
        assertNull(driver.initial);
        assertEquals(42, cache.handle());
        cache.close(false);
        assertEquals(0, driver.reads);
        assertEquals(1, driver.destroys);
    }

    @Test
    void loadsAndReplacesExactDriverDataOnlyAtDeviceBoundaries() throws IOException {
        directory = directory.resolve("new-cache");
        Driver first = new Driver();
        VulkanPipelineCache cache = new VulkanPipelineCache(first, store());
        assertFalse(cache.loaded());
        assertFalse(Files.exists(directory));
        assertEquals(42, cache.handle());
        assertEquals(0, first.reads);
        cache.close();
        assertEquals(0, cache.handle());
        cache.close();
        assertEquals(1, first.destroys);
        assertEquals(2, first.reads);

        Driver second = new Driver();
        try (VulkanPipelineCache warm = new VulkanPipelineCache(second, store())) {
            assertTrue(warm.loaded());
            assertArrayEquals(first.snapshot, second.initial);
            second.snapshot[39]++;
        }
        Driver third = new Driver();
        VulkanPipelineCache reloaded = new VulkanPipelineCache(third, store());
        assertArrayEquals(second.snapshot, third.initial);
        reloaded.close(false);
        assertEquals(0, third.reads);
        assertEquals(1, third.destroys);
        try (Stream<Path> files = Files.list(directory)) {
            assertEquals(1, files.count());
        }
    }

    @Test
    void isolatesDeviceAndDriverVersionsEvenIfTheFileIsCopied() throws IOException {
        Store source = store();
        new VulkanPipelineCache(new Driver(), source).close();
        for (Store other : new Store[]{
            new Store(directory, VENDOR + 1, DEVICE, DRIVER, UUID),
            new Store(directory, VENDOR, DEVICE + 1, DRIVER, UUID),
            new Store(directory, VENDOR, DEVICE, DRIVER + 1, UUID),
            new Store(directory, VENDOR, DEVICE, DRIVER, new byte[16])
        }) {
            assertNotEquals(source.file, other.file);
            Files.copy(source.file, other.file);
            Driver driver = new Driver();
            new VulkanPipelineCache(driver, other).close(false);
            assertNull(driver.initial);
        }
    }

    @Test
    void rejectsDamagedMetadataPayloadAndWrongLengthBeforeCallingDriver() throws IOException {
        Path file = store().file;
        new VulkanPipelineCache(new Driver(), store()).close();
        byte[] good = Files.readAllBytes(file);
        for (int offset : new int[]{0, 4, 8, 16, 24, 28, good.length - 1}) {
            byte[] corrupt = good.clone();
            corrupt[offset]++;
            Files.write(file, corrupt);
            assertIgnored();
        }
        for (int size : new int[]{0, 31, 32, good.length - 1, good.length + 1}) {
            Files.write(file, Arrays.copyOf(good, size));
            assertIgnored();
        }
    }

    @Test
    void rejectsForeignVulkanHeaderEvenWithValidChecksum() throws IOException {
        Path file = store().file;
        new VulkanPipelineCache(new Driver(), store()).close();
        byte[] good = Files.readAllBytes(file);
        for (int field : new int[]{0, 4, 8, 12, 16, 31}) {
            byte[] corrupt = good.clone();
            corrupt[32 + field]++;
            CRC32C crc = new CRC32C();
            crc.update(corrupt, 32, corrupt.length - 32);
            ByteBuffer.wrap(corrupt).order(ByteOrder.LITTLE_ENDIAN).putInt(28, (int) crc.getValue());
            Files.write(file, corrupt);
            assertIgnored();
        }
    }

    @Test
    void boundsFileAndSnapshotSizesBeforeNativeAllocation() throws IOException {
        Path file = store().file;
        new VulkanPipelineCache(new Driver(), store()).close();
        int oversized = VulkanPipelineCache.MAX_BYTES + 1;
        try (FileChannel output = FileChannel.open(file, StandardOpenOption.WRITE)) {
            output.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(oversized).flip(), 24);
            output.write(ByteBuffer.wrap(new byte[1]), 32L + oversized - 1);
        }
        assertIgnored();
        for (long size : new long[]{0, 31, oversized, Long.MAX_VALUE}) {
            Driver driver = new Driver();
            driver.size = size;
            new VulkanPipelineCache(driver, store()).close();
            assertEquals(1, driver.reads);
            assertEquals(1, driver.destroys);
            assertEquals(32L + oversized, Files.size(file));
        }
    }

    @Test
    void retriesRejectedImportAndAllowsNullHandleIfEmptyCreationAlsoFails() {
        new VulkanPipelineCache(new Driver(), store()).close();
        for (boolean rejectEmpty : new boolean[]{false, true}) {
            Driver driver = new Driver();
            driver.rejectInitial = true;
            driver.rejectEmpty = rejectEmpty;
            VulkanPipelineCache cache = new VulkanPipelineCache(driver, store());
            assertFalse(cache.loaded());
            assertEquals(2, driver.creates);
            assertEquals(rejectEmpty ? 0 : 42, cache.handle());
            cache.close(false);
            assertEquals(rejectEmpty ? 0 : 1, driver.destroys);
        }
    }

    @Test
    void failedOrIncompleteExportPreservesThePreviousFile() throws IOException {
        Path file = store().file;
        new VulkanPipelineCache(new Driver(), store()).close();
        byte[] good = Files.readAllBytes(file);
        for (int written : new int[]{0, 39, 40}) {
            Driver driver = new Driver();
            driver.written = written;
            if (written == driver.snapshot.length) {
                driver.snapshot[0]++;
            } else {
                driver.snapshot[39]++;
            }
            new VulkanPipelineCache(driver, store()).close();
            assertEquals(1, driver.destroys);
            assertArrayEquals(good, Files.readAllBytes(file));
        }
    }

    @Test
    void memoryOnlyCacheSkipsSnapshotAndFailedReplaceStillDestroysHandle() throws IOException {
        Driver memory = new Driver();
        new VulkanPipelineCache(memory, null).close();
        assertEquals(0, memory.reads);
        assertEquals(1, memory.destroys);

        Path blocked = Files.createDirectory(store().file);
        Files.createFile(blocked.resolve("keep"));
        Driver failing = new Driver();
        new VulkanPipelineCache(failing, store()).close();
        assertEquals(1, failing.destroys);
        assertTrue(Files.exists(blocked.resolve("keep")));
        try (Stream<Path> files = Files.list(directory)) {
            assertEquals(1, files.count());
        }
    }
}
