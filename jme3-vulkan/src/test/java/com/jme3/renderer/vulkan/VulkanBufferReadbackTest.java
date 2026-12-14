/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

public class VulkanBufferReadbackTest {
    @Test
    public void reuseRequiresCompletedCommandsAndLiveTicket() {
        AtomicInteger pending = new AtomicInteger(1);
        AtomicInteger releases = new AtomicInteger();
        VulkanBufferReadback ticket = new VulkanBufferReadback(4, () -> true, () -> pending.get() == 0,
                bytes -> bytes.putInt(7), releases::incrementAndGet, pending::incrementAndGet);
        assertThrows(IllegalStateException.class, ticket::resubmit);
        pending.set(0);
        org.junit.Assert.assertTrue(ticket.resubmit());
        assertFalse(ticket.isReady());
        ticket.close();
        assertThrows(IllegalStateException.class, ticket::resubmit);
        assertEquals(1, releases.get());
    }

    @Test
    public void pendingReadDoesNotCopyAndCloseReleasesOnce() {
        AtomicInteger copies = new AtomicInteger();
        AtomicInteger releases = new AtomicInteger();
        VulkanBufferReadback request = new VulkanBufferReadback(4, () -> true, () -> false,
                bytes -> copies.incrementAndGet(), releases::incrementAndGet);
        assertFalse(request.isReady());
        assertThrows(IllegalStateException.class, () -> request.read(ByteBuffer.allocateDirect(4)));
        assertEquals(0, copies.get());
        request.close();
        request.close();
        assertEquals(1, releases.get());
        assertThrows(IllegalStateException.class, request::isReady);
    }

    @Test
    public void completedReadPreservesPositionAndDestinationGuards() {
        VulkanBufferReadback request = new VulkanBufferReadback(4, () -> true, () -> true,
                bytes -> bytes.putInt(123), () -> { });
        ByteBuffer destination = ByteBuffer.allocateDirect(12);
        for (int i = 0; i < destination.capacity(); i++) {
            destination.put(i, (byte) 73);
        }
        destination.position(4);
        request.read(destination);
        assertEquals(4, destination.position());
        assertEquals(123, destination.getInt(4));
        assertEquals(73, destination.get(3));
        assertEquals(73, destination.get(8));
        assertThrows(IllegalArgumentException.class, () -> request.read(ByteBuffer.allocate(4)));
        assertThrows(IllegalArgumentException.class, () -> request.read(ByteBuffer.allocateDirect(3)));
        request.close();
    }

    @Test
    public void lostDeviceRejectsReadsAndCloseNeedsNoNativeAccess() {
        AtomicInteger releases = new AtomicInteger();
        VulkanBufferReadback request = new VulkanBufferReadback(4, () -> false, () -> true,
                bytes -> { throw new AssertionError("Invalid device must not copy"); }, releases::incrementAndGet);
        assertThrows(IllegalStateException.class, request::isReady);
        request.close();
        request.close();
        assertEquals(0, releases.get());
    }
}
