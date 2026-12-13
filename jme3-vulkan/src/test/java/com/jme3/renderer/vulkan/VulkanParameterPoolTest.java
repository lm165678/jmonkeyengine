/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanParameterPoolTest {
    private static final class Storage implements VulkanParameterPool.Allocation {
        final int capacity;
        final long bytes;

        Storage(int capacity, long bytes) {
            this.capacity = capacity;
            this.bytes = bytes;
        }

        @Override
        public int capacity() {
            return capacity;
        }

        @Override
        public long allocationBytes() {
            return bytes;
        }
    }

    @Test
    void sizeClassesNeverUnderallocateOrOverflow() {
        assertEquals(256, VulkanParameterPool.capacityFor(1));
        assertEquals(256, VulkanParameterPool.capacityFor(256));
        assertEquals(512, VulkanParameterPool.capacityFor(257));
        assertEquals(1024, VulkanParameterPool.capacityFor(1024));
        assertEquals(1 << 30, VulkanParameterPool.capacityFor(1 << 30));
        assertThrows(IllegalArgumentException.class, () -> VulkanParameterPool.capacityFor(0));
        assertThrows(IllegalArgumentException.class, () -> VulkanParameterPool.capacityFor(Integer.MAX_VALUE));
    }

    @Test
    void budgetsUseNativeAllocationBytesInsteadOfLogicalBufferSize() {
        VulkanParameterPool<Storage> pool = new VulkanParameterPool<>(131072, 8);
        Storage first = new Storage(256, 65536);
        Storage second = new Storage(512, 65536);
        assertTrue(pool.retain(first));
        assertTrue(pool.retain(second));
        assertFalse(pool.retain(new Storage(256, 65536)));
        assertSame(first, pool.take(256));
        assertNull(pool.take(256), "An active allocation must not be handed out twice");
        assertTrue(pool.retain(first));
        assertSame(second, pool.take(512));
        assertFalse(pool.retain(new Storage(256, 131073)));
        List<Storage> freed = new ArrayList<>();
        pool.clear(freed::add);
        pool.clear(freed::add);
        assertEquals(List.of(first), freed);
    }

    @Test
    void allocationCountIsBoundedAndClearRestoresBudget() {
        VulkanParameterPool<Storage> pool = new VulkanParameterPool<>(4096, 1);
        Storage first = new Storage(256, 256);
        Storage second = new Storage(512, 512);
        assertTrue(pool.retain(first));
        assertFalse(pool.retain(second));
        assertNull(pool.take(512));
        pool.clear(ignored -> { });
        assertTrue(pool.retain(second));
        assertSame(second, pool.take(512));
        assertThrows(IllegalArgumentException.class, () -> pool.retain(new Storage(512, 256)));
    }
}
