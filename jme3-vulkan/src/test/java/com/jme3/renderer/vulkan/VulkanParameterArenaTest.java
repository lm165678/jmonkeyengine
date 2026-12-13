package com.jme3.renderer.vulkan;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanParameterArenaTest {
    private static final class Buffer implements VulkanParameterPool.Allocation {
        final int size;
        final long bytes;

        Buffer(int size, long bytes) {
            this.size = size;
            this.bytes = bytes;
        }

        public int capacity() {
            return size;
        }

        public long allocationBytes() {
            return bytes;
        }
    }

    @Test
    void alignedSlicesNeverReuseLiveGpuBytes() {
        List<Buffer> freed = new ArrayList<>();
        VulkanParameterArena<Buffer> arena = new VulkanParameterArena<>(256, 1024, 4096, 4,
                size -> new Buffer(size, size), freed::add);
        VulkanParameterArena.Slice<Buffer> first = arena.allocate(4);
        VulkanParameterArena.Slice<Buffer> second = arena.allocate(260);
        assertSame(first.buffer, second.buffer);
        assertEquals(0, first.offset);
        assertEquals(256, second.offset);
        arena.release(first);
        VulkanParameterArena.Slice<Buffer> third = arena.allocate(256);
        assertSame(second.buffer, third.buffer);
        assertEquals(768, third.offset);
        VulkanParameterArena.Slice<Buffer> nextPage = arena.allocate(4);
        assertNotSame(second.buffer, nextPage.buffer);
        arena.release(second);
        arena.release(third);
        arena.release(nextPage);
        VulkanParameterArena.Slice<Buffer> reused = arena.allocate(4);
        assertTrue(reused.buffer == second.buffer || reused.buffer == nextPage.buffer);
        assertEquals(0, reused.offset);
        arena.release(reused);
        arena.closeAfterIdle();
        assertEquals(2, freed.size());
    }

    @Test
    void hundredsOfSmallBindingsSharePagesAndRespectActualMemoryBudget() {
        List<Buffer> allocated = new ArrayList<>();
        List<Buffer> freed = new ArrayList<>();
        VulkanParameterArena<Buffer> arena = new VulkanParameterArena<>(256, 65536, 65536, 8, size -> {
            Buffer buffer = new Buffer(size, size + 4096L);
            allocated.add(buffer);
            return buffer;
        }, freed::add);
        List<VulkanParameterArena.Slice<Buffer>> slices = new ArrayList<>();
        for (int i = 0; i < 512; i++) {
            slices.add(arena.allocate(64));
        }
        assertEquals(2, allocated.size());
        for (VulkanParameterArena.Slice<Buffer> slice : slices) {
            arena.release(slice);
        }
        assertEquals(2, freed.size());
        arena.closeAfterIdle();
        assertEquals(2, freed.size());
    }

    @Test
    void rejectsDuplicateRetirementAndDrainsActiveAndCachedPagesOnce() {
        List<Buffer> freed = new ArrayList<>();
        VulkanParameterArena<Buffer> arena = new VulkanParameterArena<>(256, 1024, 8192, 4,
                size -> new Buffer(size, size), freed::add);
        VulkanParameterArena.Slice<Buffer> cached = arena.allocate(1024);
        arena.allocate(2048);
        arena.release(cached);
        assertThrows(IllegalStateException.class, () -> arena.release(cached));
        arena.closeAfterIdle();
        arena.closeAfterIdle();
        assertEquals(2, freed.size());
        assertThrows(IllegalStateException.class, () -> arena.allocate(4));
    }
}
