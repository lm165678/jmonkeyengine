/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Device-thread producer of immutable native command batches. Workers own their
 * command pools; the producer executes secondaries. Whole-pass mode returns
 * primary-buffer futures for ordered submission by the producer or recorder0.
 * Pass order, including transparent draws and attachment clears, is preserved.
 */
final class VulkanParallelRecorder {
    private static final int WORDS = 11;
    private static final int PIPELINE = 1;
    private static final int DESCRIPTOR = 2;
    private static final int VERTEX = 3;
    private static final int INDEX = 4;
    private static final int VIEWPORT = 5;
    private static final int SCISSOR = 6;
    private static final int DRAW = 7;
    private static final int INDEXED = 8;
    private static final int INDIRECT = 9;
    private static final int CLEAR = 10;
    private static final int BEGIN_PASS = 11;
    private static final int END_PASS = 12;
    private static final int IMAGE_BARRIER = 13;
    private static final int BUFFER_UPDATE = 14;
    private static final int DISPATCH = 15;
    private static final int MEMORY_BARRIER = 16;
    private static final int MAX_BATCHES_PER_SLOT = 4096;
    private static final int SNAPSHOT_BYTES_PER_POOL = 4 * 1024 * 1024;

    private static final class PassHeader {
        VkRenderPassBeginInfo passBegin;
        VkClearValue.Buffer passClear;

        void capture(VkRenderPassBeginInfo source) {
            if (passBegin == null) {
                passBegin = VkRenderPassBeginInfo.calloc();
            }
            passBegin.set(source);
            int count = source.clearValueCount();
            if (count > 0) {
                if (passClear == null || passClear.capacity() < count) {
                    if (passClear != null) {
                        passClear.free();
                    }
                    passClear = VkClearValue.calloc(count);
                }
                passClear.limit(count);
                org.lwjgl.system.MemoryUtil.memCopy(source.pClearValues().address(), passClear.address(),
                        (long) count * VkClearValue.SIZEOF);
                passBegin.pClearValues(passClear);
            } else {
                passBegin.pClearValues(null);
            }
        }

        void close() {
            if (passBegin != null) {
                passBegin.free();
            }
            if (passClear != null) {
                passClear.free();
            }
        }

        boolean matches(PassHeader other) {
            if (passBegin.renderPass() != other.passBegin.renderPass()
                    || passBegin.framebuffer() != other.passBegin.framebuffer()
                    || passBegin.clearValueCount() != other.passBegin.clearValueCount()) {
                return false;
            }
            VkRect2D a = passBegin.renderArea();
            VkRect2D b = other.passBegin.renderArea();
            if (a.offset().x() != b.offset().x() || a.offset().y() != b.offset().y()
                    || a.extent().width() != b.extent().width() || a.extent().height() != b.extent().height()) {
                return false;
            }
            int bytes = passBegin.clearValueCount() * VkClearValue.SIZEOF;
            for (int i = 0; i < bytes; i += Long.BYTES) {
                if (org.lwjgl.system.MemoryUtil.memGetLong(passClear.address() + i)
                        != org.lwjgl.system.MemoryUtil.memGetLong(other.passClear.address() + i)) {
                    return false;
                }
            }
            return true;
        }
    }

    private static final class Batch {
        long[] words = new long[WORDS * 1024];
        int size;
        int draws;
        int operations;
        int slot;
        long epoch;
        long renderPass;
        long framebuffer;
        CompletableFuture<VkCommandBuffer> result;
        final ArrayList<PassHeader> headers = new ArrayList<>();
        int passes;
        java.nio.ByteBuffer uploads;
        int uploadBytes;
        long resourceGeneration;
        boolean primary;
        int ordinal;
        Reservation reservation;

        void add(int operation, long a, long b, long c, long d, long e,
                long f, long g, long h, long i, long j) {
            if (size >= WORDS * 65536) {
                throw new IllegalStateException("Vulkan recording packet exceeds 65536 commands");
            }
            if (size + WORDS > words.length) {
                words = Arrays.copyOf(words, Math.min(WORDS * 65536, Math.multiplyExact(words.length, 2)));
            }
            words[size++] = operation;
            words[size++] = a;
            words[size++] = b;
            words[size++] = c;
            words[size++] = d;
            words[size++] = e;
            words[size++] = f;
            words[size++] = g;
            words[size++] = h;
            words[size++] = i;
            words[size++] = j;
        }

        void capturePass(VkRenderPassBeginInfo source) {
            if (passes == headers.size()) {
                headers.add(new PassHeader());
            }
            headers.get(passes).capture(source);
            add(BEGIN_PASS, passes++, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }

        void close() {
            for (PassHeader header : headers) {
                header.close();
            }
            if (uploads != null) {
                org.lwjgl.system.MemoryUtil.memFree(uploads);
            }
        }
    }

    private static final class Pool {
        long handle;
        long epoch = -1;
        int used;
        final List<VkCommandBuffer> buffers = new ArrayList<>();
        final List<Snapshot> snapshots = new ArrayList<>();
        long snapshotBytes;
        // Producer-only reservation order. Native pool operations stay on Worker.
        long reservationEpoch = -1;
        int reserved;
        final ArrayList<Reservation> reservations = new ArrayList<>();
    }

    private static final class Reservation {
        CompletableFuture<VkCommandBuffer> completion;
        // Written before completion; the producer reads only after successful join.
        Snapshot snapshot;
    }

    /** GPU slot completion protects the native buffer; this owns only validation data. */
    private static final class Snapshot {
        final long[] words;
        final byte[] uploads;
        final PassHeader[] headers;
        final long generation;
        final long bytes;

        Snapshot(Batch batch) {
            words = Arrays.copyOf(batch.words, batch.size);
            uploads = new byte[batch.uploadBytes];
            if (uploads.length != 0) {
                batch.uploads.duplicate().position(0).get(uploads);
            }
            headers = new PassHeader[batch.passes];
            for (int i = 0; i < headers.length; i++) {
                headers[i] = new PassHeader();
                headers[i].capture(batch.headers.get(i).passBegin);
            }
            generation = batch.resourceGeneration;
            bytes = estimate(batch);
        }

        static long estimate(Batch batch) {
            long bytes = (long) batch.size * Long.BYTES + batch.uploadBytes + 128;
            for (int i = 0; i < batch.passes; i++) {
                bytes += 128L + (long) batch.headers.get(i).passBegin.clearValueCount() * VkClearValue.SIZEOF;
            }
            return bytes;
        }

        boolean matches(Batch batch) {
            if (generation != batch.resourceGeneration || words.length != batch.size
                    || headers.length != batch.passes || uploads.length != batch.uploadBytes
                    || !Arrays.equals(words, 0, words.length, batch.words, 0, batch.size)) {
                return false;
            }
            for (int i = 0; i < headers.length; i++) {
                if (!headers[i].matches(batch.headers.get(i))) {
                    return false;
                }
            }
            for (int i = 0; i < uploads.length; i++) {
                if (uploads[i] != batch.uploads.get(i)) {
                    return false;
                }
            }
            return true;
        }

        void close() {
            for (PassHeader header : headers) {
                header.close();
            }
        }
    }

    private final class Worker {
        final Pool[] pools;
        final Pool[] secondaryPools;
        final ExecutorService executor;
        volatile long completed;
        volatile long reused;

        Worker(int index, int slots, boolean asynchronous) {
            pools = new Pool[slots];
            secondaryPools = new Pool[slots];
            for (int i = 0; i < slots; i++) {
                pools[i] = new Pool();
                secondaryPools[i] = new Pool();
            }
            executor = asynchronous ? Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "jME3 Vulkan Recorder " + index);
                thread.setDaemon(true);
                return thread;
            }) : null;
        }

        VkCommandBuffer record(Batch batch) {
            Pool pool = batch.primary ? pools[batch.slot] : secondaryPools[batch.slot];
            try (MemoryStack stack = MemoryStack.stackPush()) {
                if (pool.handle == 0) {
                    VkCommandPoolCreateInfo info = VkCommandPoolCreateInfo.calloc(stack).sType$Default()
                            .queueFamilyIndex(family).flags(VK_COMMAND_POOL_CREATE_TRANSIENT_BIT
                                    | (reuseCommands && batch.primary ? VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT : 0));
                    java.nio.LongBuffer result = stack.mallocLong(1);
                    check(vkCreateCommandPool(device, info, null, result), "create secondary pool");
                    pool.handle = result.get(0);
                }
                if (pool.epoch != batch.epoch) {
                    // The primary slot fence was drained before publishing this epoch.
                    if (!reuseCommands || !batch.primary) {
                        check(vkResetCommandPool(device, pool.handle, 0), "reset secondary pool");
                    }
                    pool.epoch = batch.epoch;
                    pool.used = 0;
                }
                if (pool.used == MAX_BATCHES_PER_SLOT) {
                    throw new IllegalStateException("Vulkan secondary command budget exceeded in one submission");
                }
                int ordinal = batch.reservation == null ? pool.used++ : batch.ordinal;
                if (ordinal == pool.buffers.size()) {
                    VkCommandBufferAllocateInfo allocate = VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                            .commandPool(pool.handle).level(batch.primary
                                    ? VK_COMMAND_BUFFER_LEVEL_PRIMARY : VK_COMMAND_BUFFER_LEVEL_SECONDARY).commandBufferCount(1);
                    PointerBuffer result = stack.mallocPointer(1);
                    check(vkAllocateCommandBuffers(device, allocate, result), "allocate secondary");
                    pool.buffers.add(new VkCommandBuffer(result.get(0), device));
                    pool.snapshots.add(null);
                }
                VkCommandBuffer buffer = pool.buffers.get(ordinal);
                if (batch.primary) {
                    if (reuseCommands) {
                        Snapshot snapshot = pool.snapshots.get(ordinal);
                        if (snapshot != null && snapshot.matches(batch)) {
                            if (batch.reservation != null) {
                                batch.reservation.snapshot = snapshot;
                            }
                            if (VulkanDrv.DRAW_DIAGNOSTICS) {
                                reused++;
                                completed++;
                            }
                            return buffer;
                        }
                        check(vkResetCommandBuffer(buffer, 0), "reset changed pass group");
                        if (snapshot != null) {
                            pool.snapshotBytes -= snapshot.bytes;
                            snapshot.close();
                            pool.snapshots.set(ordinal, null);
                        }
                        if (batch.reservation != null) {
                            batch.reservation.snapshot = null;
                        }
                    }
                    VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                            .flags(reuseCommands ? 0 : VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
                    check(vkBeginCommandBuffer(buffer, begin), "begin pass primary");
                    replay(buffer, batch, vertexBuffers.length);
                    check(vkEndCommandBuffer(buffer), "end pass primary");
                    if (reuseCommands && Snapshot.estimate(batch) <= SNAPSHOT_BYTES_PER_POOL - pool.snapshotBytes) {
                        Snapshot snapshot = new Snapshot(batch);
                        pool.snapshots.set(ordinal, snapshot);
                        pool.snapshotBytes += snapshot.bytes;
                        if (batch.reservation != null) {
                            batch.reservation.snapshot = snapshot;
                        }
                    }
                    if (VulkanDrv.DRAW_DIAGNOSTICS) {
                        completed++;
                    }
                    return buffer;
                }
                VkCommandBufferInheritanceInfo inheritance = VkCommandBufferInheritanceInfo.calloc(stack).sType$Default()
                        .renderPass(batch.renderPass).subpass(0).framebuffer(batch.framebuffer);
                VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                        .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT | VK_COMMAND_BUFFER_USAGE_RENDER_PASS_CONTINUE_BIT)
                        .pInheritanceInfo(inheritance);
                check(vkBeginCommandBuffer(buffer, begin), "begin secondary");
                replay(buffer, batch, vertexBuffers.length);
                check(vkEndCommandBuffer(buffer), "end secondary");
                if (VulkanDrv.DRAW_DIAGNOSTICS) {
                    completed++;
                }
                return buffer;
            }
        }

        void destroy() {
            destroyPools(pools);
            destroyPools(secondaryPools);
        }

        private void destroyPools(Pool[] owned) {
            for (Pool pool : owned) {
                if (pool.handle != 0) {
                    vkDestroyCommandPool(device, pool.handle, null);
                    pool.handle = 0;
                }
                pool.buffers.clear();
                pool.reservations.clear();
                for (Snapshot snapshot : pool.snapshots) {
                    if (snapshot != null) {
                        snapshot.close();
                    }
                }
                pool.snapshots.clear();
            }
        }
    }

    private final VkDevice device;
    private final int family;
    private final int batchDraws;
    private final boolean wholePasses;
    private final int passesPerBatch;
    private final boolean reuseCommands;
    private final boolean reuseDispatch;
    private long reusedDispatches;
    private final Worker[] workers;
    private final Worker local;
    private final ArrayDeque<Batch> pending = new ArrayDeque<>();
    private final ArrayDeque<Batch> recycled = new ArrayDeque<>();
    private final long[] vertexBuffers;
    private final long[] vertexOffsets;
    private final long[] viewport = new long[6];
    private final long[] scissor = new long[4];
    private Batch current;
    private VkCommandBuffer primary;
    private int slot;
    private long epoch;
    private long renderPass;
    private long framebuffer;
    private int nextWorker;
    private long pipeline;
    private long descriptorLayout;
    private long textureTable;
    private long descriptor;
    private int descriptorOffset = -1;
    private long index;
    private long indexOffset;
    private int indexType;
    private long workerBatches;
    private long localBatches;
    private final VkRenderPassBeginInfo pendingBegin = VkRenderPassBeginInfo.calloc();
    private final PassHeader continuation = new PassHeader();
    private VkClearValue.Buffer pendingClear;
    private boolean nativePassStarted;
    private boolean primaryPass;
    private Runnable primaryContinuation;

    VulkanParallelRecorder(VkDevice device, int family, int slots, int count, int batchDraws, int maxBindings) {
        this(device, family, slots, count, batchDraws, maxBindings, false, 10);
    }

    VulkanParallelRecorder(VkDevice device, int family, int slots, int count, int batchDraws,
            int maxBindings, boolean wholePasses, int passesPerBatch) {
        this.device = device;
        this.family = family;
        this.batchDraws = batchDraws;
        this.wholePasses = wholePasses;
        reuseCommands = wholePasses && Boolean.getBoolean("jme.vulkan.reusePassCommands");
        reuseDispatch = reuseCommands && Boolean.getBoolean("jme.vulkan.reusePassDispatch");
        this.passesPerBatch = passesPerBatch;
        vertexBuffers = new long[maxBindings];
        vertexOffsets = new long[maxBindings];
        workers = new Worker[count];
        for (int i = 0; i < count; i++) {
            workers[i] = new Worker(i, slots, true);
        }
        local = new Worker(count, slots, false);
    }

    void setPrimaryContinuation(Runnable continuation) {
        primaryContinuation = java.util.Objects.requireNonNull(continuation, "continuation");
    }

    void begin(VkCommandBuffer primary, int slot, long epoch, VkRenderPassBeginInfo begin,
            int width, int height, boolean primaryPass) {
        if (!primaryPass && (current != null || !pending.isEmpty())) {
            throw new IllegalStateException("Previous parallel pass has not ended");
        }
        this.primaryPass = primaryPass;
        this.primary = primary;
        this.slot = slot;
        this.epoch = epoch;
        this.renderPass = begin.renderPass();
        this.framebuffer = begin.framebuffer();
        // The caller's stack data expires before the first batch is published.
        // Own the small pass header until we choose inline or secondary contents.
        if (!primaryPass) {
            pendingBegin.set(begin);
            int clearCount = begin.clearValueCount();
            if (clearCount > 0) {
                if (pendingClear == null || pendingClear.capacity() < clearCount) {
                    if (pendingClear != null) {
                        pendingClear.free();
                    }
                    pendingClear = VkClearValue.calloc(clearCount);
                }
                pendingClear.limit(clearCount);
                org.lwjgl.system.MemoryUtil.memCopy(begin.pClearValues().address(), pendingClear.address(),
                        (long) clearCount * VkClearValue.SIZEOF);
                pendingBegin.pClearValues(pendingClear);
            } else {
                pendingBegin.pClearValues(null);
            }
        }
        nativePassStarted = false;
        pipeline = descriptorLayout = descriptor = index = indexOffset = 0;
        descriptorOffset = -1;
        Arrays.fill(vertexBuffers, 0);
        viewport[0] = viewport[1] = viewport[4] = 0;
        viewport[2] = Float.floatToRawIntBits(width);
        viewport[3] = Float.floatToRawIntBits(height);
        viewport[5] = Float.floatToRawIntBits(1);
        scissor[0] = scissor[1] = 0;
        scissor[2] = width;
        scissor[3] = height;
        if (primaryPass) {
            Batch batch = batch();
            batch.capturePass(begin);
            batch.add(VIEWPORT, viewport[0], viewport[1], viewport[2], viewport[3], viewport[4], viewport[5], 0, 0, 0, 0);
            batch.add(SCISSOR, scissor[0], scissor[1], scissor[2], scissor[3], 0, 0, 0, 0, 0, 0);
        }
    }

    void segment(int slot, long epoch) {
        primaryPass = true;
        if (current == null) {
            collectCompletedPasses(false);
            if (pending.size() >= workers.length * 2) {
                pending.getFirst().result.join();
                collectCompletedPasses(false);
            }
            this.slot = slot;
            this.epoch = epoch;
        }
    }

    void imageBarrier(int sourceStages, int destinationStages, VkImageMemoryBarrier barrier) {
        batch().add(IMAGE_BARRIER, sourceStages, destinationStages, barrier.image(),
                barrier.oldLayout(), barrier.newLayout(), barrier.srcAccessMask(), barrier.dstAccessMask(),
                barrier.subresourceRange().aspectMask(), barrier.subresourceRange().levelCount(),
                barrier.subresourceRange().layerCount());
    }

    void memoryBarrier(int sourceStages, int destinationStages, int sourceAccess, int destinationAccess) {
        batch().add(MEMORY_BARRIER, sourceStages, destinationStages, sourceAccess, destinationAccess,
                0, 0, 0, 0, 0, 0);
    }

    void dispatch(long pipeline, long layout, long descriptor, int offset, int x, int y, int z) {
        batch().add(DISPATCH, pipeline, layout, descriptor, offset, x, y, z, 0, 0, 0);
    }

    boolean canAppendUpdate(int bytes) {
        return current == null || current.uploadBytes <= 128 * 1024 - bytes;
    }

    void updateBuffer(long buffer, long offset, java.nio.ByteBuffer data) {
        Batch batch = batch();
        if (batch.uploads == null) {
            batch.uploads = org.lwjgl.system.MemoryUtil.memAlloc(128 * 1024);
        }
        int bytes = data.remaining();
        org.lwjgl.system.MemoryUtil.memCopy(org.lwjgl.system.MemoryUtil.memAddress(data),
                org.lwjgl.system.MemoryUtil.memAddress(batch.uploads) + batch.uploadBytes, bytes);
        batch.add(BUFFER_UPDATE, buffer, offset, batch.uploadBytes, bytes, 0, 0, 0, 0, 0, 0);
        batch.uploadBytes += bytes;
    }

    private Batch batch() {
        if (current == null) {
            current = recycled.pollFirst();
            if (current == null) {
                current = new Batch();
            }
            current.slot = slot;
            current.epoch = epoch;
            current.renderPass = renderPass;
            current.framebuffer = framebuffer;
            current.primary = primaryPass;
            if (primaryPass) {
                return current;
            }
            current.add(VIEWPORT, viewport[0], viewport[1], viewport[2], viewport[3], viewport[4], viewport[5], 0, 0, 0, 0);
            current.add(SCISSOR, scissor[0], scissor[1], scissor[2], scissor[3], 0, 0, 0, 0, 0, 0);
            if (pipeline != 0) {
                current.add(PIPELINE, pipeline, 0, 0, 0, 0, 0, 0, 0, 0, 0);
            }
            if (descriptor != 0) {
                current.add(DESCRIPTOR, descriptorLayout, descriptor, descriptorOffset, textureTable, 0, 0, 0, 0, 0, 0);
            }
            for (int binding = 0; binding < vertexBuffers.length; binding++) {
                if (vertexBuffers[binding] != 0) {
                    current.add(VERTEX, binding, vertexBuffers[binding], vertexOffsets[binding], 0, 0, 0, 0, 0, 0, 0);
                }
            }
            if (index != 0) {
                current.add(INDEX, index, indexOffset, indexType, 0, 0, 0, 0, 0, 0, 0);
            }
        }
        return current;
    }

    void pipeline(long value) {
        if (pipeline != value) {
            batch().add(PIPELINE, value, 0, 0, 0, 0, 0, 0, 0, 0, 0);
            pipeline = value;
        }
    }

    void descriptor(long layout, long value, int dynamicOffset) {
        descriptor(layout, value, dynamicOffset, 0);
    }

    void descriptor(long layout, long value, int dynamicOffset, long table) {
        // The table is fixed for the lifetime of its pipeline layout. Carry it
        // through secondary buffer splits without changing the v67 batch format.
        if (descriptor != value || descriptorLayout != layout || descriptorOffset != dynamicOffset) {
            batch().add(DESCRIPTOR, layout, value, dynamicOffset, table, 0, 0, 0, 0, 0, 0);
            textureTable = table;
            descriptorLayout = layout;
            descriptor = value;
            descriptorOffset = dynamicOffset;
        }
    }

    void vertex(int binding, long buffer, long offset) {
        if (vertexBuffers[binding] != buffer || vertexOffsets[binding] != offset) {
            batch().add(VERTEX, binding, buffer, offset, 0, 0, 0, 0, 0, 0, 0);
            vertexBuffers[binding] = buffer;
            vertexOffsets[binding] = offset;
        }
    }

    void index(long buffer, long offset, int type) {
        if (index != buffer || indexOffset != offset || indexType != type) {
            batch().add(INDEX, buffer, offset, type, 0, 0, 0, 0, 0, 0, 0);
            index = buffer;
            indexOffset = offset;
            indexType = type;
        }
    }

    void viewport(int x, int y, int width, int height, float near, float far) {
        long a = Float.floatToRawIntBits(x);
        long b = Float.floatToRawIntBits(y);
        long c = Float.floatToRawIntBits(width);
        long d = Float.floatToRawIntBits(height);
        long e = Float.floatToRawIntBits(near);
        long f = Float.floatToRawIntBits(far);
        if (viewport[0] != a || viewport[1] != b || viewport[2] != c || viewport[3] != d || viewport[4] != e || viewport[5] != f) {
            batch().add(VIEWPORT, a, b, c, d, e, f, 0, 0, 0, 0);
            viewport[0] = a;
            viewport[1] = b;
            viewport[2] = c;
            viewport[3] = d;
            viewport[4] = e;
            viewport[5] = f;
        }
    }

    void scissor(int x, int y, int width, int height) {
        if (scissor[0] != x || scissor[1] != y || scissor[2] != width || scissor[3] != height) {
            batch().add(SCISSOR, x, y, width, height, 0, 0, 0, 0, 0, 0);
            scissor[0] = x;
            scissor[1] = y;
            scissor[2] = width;
            scissor[3] = height;
        }
    }

    void clear(int colors, int aspects, float r, float g, float b, float a, int x, int y, int width, int height) {
        batch().add(CLEAR, colors, aspects, Float.floatToRawIntBits(r), Float.floatToRawIntBits(g),
                Float.floatToRawIntBits(b), Float.floatToRawIntBits(a), x, y, width, height);
        current.operations++;
        split();
    }

    void draw(boolean indexed, int count, int instances, int first, int baseVertex, int firstInstance) {
        batch().add(indexed ? INDEXED : DRAW, count, instances, first, baseVertex, firstInstance, 0, 0, 0, 0, 0);
        current.operations++;
        current.draws++;
        split();
    }

    void indirect(long buffer, long offset, int count, long counter, long counterOffset) {
        batch().add(INDIRECT, buffer, offset, count, counter, counterOffset, 0, 0, 0, 0, 0);
        current.operations++;
        current.draws++;
        split();
    }

    private void split() {
        if (primaryPass) {
            if (current.draws >= batchDraws || current.size >= WORDS * 8192) {
                primaryContinuation.run();
            }
            return;
        }
        if (current.draws >= batchDraws || current.size >= WORDS * 8192) {
            publish(true);
        }
    }

    private void publish(boolean asynchronous) {
        Batch ready = current;
        current = null;
        if (ready == null) {
            return;
        }
        if (ready.operations == 0) {
            recycle(ready);
            return;
        }
        if (!nativePassStarted) {
            vkCmdBeginRenderPass(primary, pendingBegin, VK_SUBPASS_CONTENTS_SECONDARY_COMMAND_BUFFERS);
            nativePassStarted = true;
        }
        // Bound both outstanding worker tasks and producer packet storage.
        if (pending.size() >= workers.length * 2) {
            executeFirst();
        }
        if (asynchronous) {
            Worker worker = workers[nextWorker];
            nextWorker = (nextWorker + 1) % workers.length;
            ready.result = CompletableFuture.supplyAsync(() -> worker.record(ready), worker.executor);
            if (VulkanDrv.DRAW_DIAGNOSTICS) {
                workerBatches++;
            }
        } else {
            ready.result = CompletableFuture.completedFuture(local.record(ready));
            if (VulkanDrv.DRAW_DIAGNOSTICS) {
                localBatches++;
            }
        }
        pending.addLast(ready);
    }

    private void executeFirst() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer buffers = stack.mallocPointer(pending.size());
            for (Batch ready : pending) {
                // Wait for the oldest batch, then drain the completed prefix.
                // Secondary execution order is unchanged, including blending.
                if (buffers.position() != 0 && !ready.result.isDone()) {
                    break;
                }
                buffers.put(ready.result.join());
            }
            int count = buffers.position();
            buffers.flip();
            vkCmdExecuteCommands(primary, buffers);
            for (int i = 0; i < count; i++) {
                recycle(pending.removeFirst());
            }
        }
    }

    private void recycle(Batch batch) {
        batch.size = batch.draws = batch.operations = batch.passes = batch.uploadBytes = 0;
        batch.result = null;
        batch.reservation = null;
        recycled.addLast(batch);
    }

    void end() {
        if (!nativePassStarted) {
            // No worker batch was published: replay directly in the primary,
            // including clear-only passes, without a secondary allocation/begin/end.
            vkCmdBeginRenderPass(primary, pendingBegin, VK_SUBPASS_CONTENTS_INLINE);
            nativePassStarted = true;
            if (current != null) {
                if (current.operations != 0) {
                    replay(primary, current, vertexBuffers.length);
                    if (VulkanDrv.DRAW_DIAGNOSTICS) {
                        localBatches++;
                    }
                }
                recycle(current);
                current = null;
            }
            return;
        }
        publish(false);
        while (!pending.isEmpty()) {
            executeFirst();
        }
    }

    /** Publish a growing pass without repeating clears or losing graphics state. */
    CompletableFuture<VkCommandBuffer> continuePrimaryPass(long resourceGeneration, long preservedPass) {
        continuation.capture(current.headers.get(current.passes - 1).passBegin);
        continuation.passBegin.renderPass(preservedPass);
        current.add(END_PASS, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        CompletableFuture<VkCommandBuffer> result = finishSegment(resourceGeneration);
        segment(slot, epoch);
        renderPass = preservedPass;
        Batch next = batch();
        next.capturePass(continuation.passBegin);
        // A primary buffer has no inherited bindings. Preserve the producer's
        // logical pass state while restoring it in the new native buffer.
        next.add(VIEWPORT, viewport[0], viewport[1], viewport[2], viewport[3], viewport[4], viewport[5], 0, 0, 0, 0);
        next.add(SCISSOR, scissor[0], scissor[1], scissor[2], scissor[3], 0, 0, 0, 0, 0, 0);
        if (pipeline != 0) {
            next.add(PIPELINE, pipeline, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        if (descriptor != 0) {
            next.add(DESCRIPTOR, descriptorLayout, descriptor, descriptorOffset, textureTable, 0, 0, 0, 0, 0, 0);
        }
        for (int binding = 0; binding < vertexBuffers.length; binding++) {
            if (vertexBuffers[binding] != 0) {
                next.add(VERTEX, binding, vertexBuffers[binding], vertexOffsets[binding], 0, 0, 0, 0, 0, 0, 0);
            }
        }
        if (index != 0) {
            next.add(INDEX, index, indexOffset, indexType, 0, 0, 0, 0, 0, 0, 0);
        }
        return result;
    }

    /** Owns the complete native pass; the queue submits its future in original order. */
    CompletableFuture<VkCommandBuffer> endPrimaryPass(long resourceGeneration) {
        if (!primaryPass) {
            throw new IllegalStateException("Whole-pass recording is disabled");
        }
        batch().add(END_PASS, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        return current.passes >= passesPerBatch || current.draws >= batchDraws
                || current.size >= WORDS * 8192 ? finishSegment(resourceGeneration) : null;
    }

    CompletableFuture<VkCommandBuffer> finishSegment(long resourceGeneration) {
        Batch ready = current;
        if (ready == null) {
            return null;
        }
        current = null;
        ready.resourceGeneration = resourceGeneration;
        Worker worker = workers[nextWorker];
        nextWorker = (nextWorker + 1) % workers.length;
        if (reuseDispatch) {
            Pool pool = worker.pools[ready.slot];
            if (pool.reservationEpoch != ready.epoch) {
                // The device has drained this submission slot's GPU fence and
                // host submission before exposing the new epoch to the producer.
                pool.reservationEpoch = ready.epoch;
                pool.reserved = 0;
            }
            if (pool.reserved == MAX_BATCHES_PER_SLOT) {
                throw new IllegalStateException("Vulkan pass reservation budget exceeded");
            }
            ready.ordinal = pool.reserved++;
            if (ready.ordinal == pool.reservations.size()) {
                pool.reservations.add(new Reservation());
            }
            Reservation reservation = pool.reservations.get(ready.ordinal);
            ready.reservation = reservation;
            CompletableFuture<VkCommandBuffer> previous = reservation.completion;
            if (previous != null && previous.isDone() && !previous.isCompletedExceptionally()) {
                previous.join();
                Snapshot snapshot = reservation.snapshot;
                if (snapshot != null && snapshot.matches(ready)) {
                    if (VulkanDrv.DRAW_DIAGNOSTICS) {
                        reusedDispatches++;
                    }
                    recycle(ready);
                    return previous;
                }
            }
        }
        ready.result = CompletableFuture.supplyAsync(() -> worker.record(ready), worker.executor);
        if (ready.reservation != null) {
            ready.reservation.completion = ready.result;
        }
        pending.addLast(ready);
        if (VulkanDrv.DRAW_DIAGNOSTICS) {
            workerBatches++;
        }
        return ready.result;
    }

    /** Recycles CPU packets only after their workers finished reading them. */
    void collectCompletedPasses(boolean wait) {
        if (!wholePasses) {
            return;
        }
        while (!pending.isEmpty()) {
            Batch ready = pending.getFirst();
            if (!wait && !ready.result.isDone()) {
                break;
            }
            ready.result.join();
            recycle(pending.removeFirst());
        }
    }

    void recordedInlinePass() {
        if (VulkanDrv.DRAW_DIAGNOSTICS) {
            localBatches++;
        }
    }

    /** One executor serializes all native submissions, independently of pass completion order. */
    CompletableFuture<Void> submitOrdered(VkQueue queue, List<Object> ordered, long fence) {
        return CompletableFuture.runAsync(() -> {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer buffers = stack.mallocPointer(ordered.size());
                for (Object entry : ordered) {
                    VkCommandBuffer buffer = entry instanceof VkCommandBuffer ? (VkCommandBuffer) entry
                            : (VkCommandBuffer) ((CompletableFuture<?>) entry).join();
                    buffers.put(buffer);
                }
                VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType$Default().pCommandBuffers(buffers.flip());
                check(vkQueueSubmit(queue, submit, fence), "submit ordered pass groups");
            }
        }, workers[0].executor);
    }

    /** Waits for host recording even if a different task has failed. No GPU wait. */
    void awaitWorkers() {
        for (Batch batch : pending) {
            batch.result.handle((result, failure) -> null).join();
        }
    }

    /** Device has completed all submitted work, or is lost, before this call. */
    void closeAfterIdle() {
        awaitWorkers();
        continuation.close();
        if (VulkanDrv.DRAW_DIAGNOSTICS && reuseDispatch) {
            System.out.println("NATIVE_PASS_DISPATCH_REUSED count=" + reusedDispatches);
        }
        if (VulkanDrv.DRAW_DIAGNOSTICS && reuseCommands) {
            long reused = 0;
            long completed = 0;
            for (Worker worker : workers) {
                reused += worker.reused;
                completed += worker.completed;
            }
            System.out.println("NATIVE_PASS_COMMANDS reused=" + reused + " recorded=" + (completed - reused));
        }
        for (Worker worker : workers) {
            try {
                CompletableFuture.runAsync(worker::destroy, worker.executor).join();
            } finally {
                worker.executor.shutdown();
            }
        }
        local.destroy();
        for (Batch batch : pending) {
            batch.close();
        }
        for (Batch batch : recycled) {
            batch.close();
        }
        if (current != null) {
            current.close();
        }
        pendingBegin.free();
        if (pendingClear != null) {
            pendingClear.free();
            pendingClear = null;
        }
        pending.clear();
        recycled.clear();
        current = null;
    }

    long[] statistics() {
        long completed = 0;
        long usedWorkers = 0;
        for (Worker worker : workers) {
            long count = worker.completed;
            completed += count;
            if (count != 0) {
                usedWorkers++;
            }
        }
        return new long[]{workerBatches, localBatches, completed, usedWorkers};
    }

    private static void replay(VkCommandBuffer buffer, Batch batch, int vertexBindingCount) {
        long[] w = batch.words;
        // Vulkan consumes these arguments during each call. Reuse scratch space
        // for the whole batch instead of entering a stack scope for every opcode.
        try (MemoryStack stack = MemoryStack.stackPush()) {
            java.nio.LongBuffer handle = stack.mallocLong(1);
            java.nio.LongBuffer pairedSets = null;
            java.nio.LongBuffer vertices = stack.mallocLong(vertexBindingCount);
            java.nio.LongBuffer vertexOffsets = stack.mallocLong(vertexBindingCount);
            java.nio.IntBuffer dynamicOffset = stack.mallocInt(1);
            VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
            VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
            VkImageMemoryBarrier.Buffer imageBarrier = null;
            VkBufferMemoryBarrier.Buffer bufferBarrier = null;
            VkMemoryBarrier.Buffer memoryBarrier = null;
            for (int p = 0; p < batch.size; p += WORDS) {
                int op = (int) w[p];
                long a = w[p + 1];
                long b = w[p + 2];
                long c = w[p + 3];
                long d = w[p + 4];
                long e = w[p + 5];
                switch (op) {
                    case BEGIN_PASS:
                        vkCmdBeginRenderPass(buffer, batch.headers.get((int) a).passBegin, VK_SUBPASS_CONTENTS_INLINE);
                        break;
                    case END_PASS:
                        vkCmdEndRenderPass(buffer);
                        break;
                    case IMAGE_BARRIER:
                        if (imageBarrier == null) {
                            imageBarrier = VkImageMemoryBarrier.calloc(16, stack);
                        }
                        imageBarrier.clear();
                        int barriers = 0;
                        do {
                            VkImageMemoryBarrier next = imageBarrier.get(barriers++);
                            next.sType$Default().srcAccessMask((int) w[p + 6]).dstAccessMask((int) w[p + 7])
                                    .oldLayout((int) w[p + 4]).newLayout((int) w[p + 5]).image(w[p + 3])
                                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED);
                            next.subresourceRange().aspectMask((int) w[p + 8]).baseMipLevel(0)
                                    .levelCount((int) w[p + 9]).baseArrayLayer(0).layerCount((int) w[p + 10]);
                            int following = p + WORDS;
                            if (barriers == imageBarrier.capacity() || following >= batch.size
                                    || w[following] != IMAGE_BARRIER || w[following + 1] != a || w[following + 2] != b) {
                                break;
                            }
                            boolean repeatedImage = false;
                            for (int i = 0; i < barriers; i++) {
                                repeatedImage |= imageBarrier.get(i).image() == w[following + 3];
                            }
                            if (repeatedImage) {
                                break;
                            }
                            p = following;
                        } while (true);
                        vkCmdPipelineBarrier(buffer, (int) a, (int) b, 0, null, null, imageBarrier.limit(barriers));
                        break;
                    case BUFFER_UPDATE:
                        if (bufferBarrier == null) {
                            bufferBarrier = VkBufferMemoryBarrier.calloc(1, stack);
                        }
                        bufferBarrier.get(0).sType$Default().buffer(a).offset(b).size(d)
                                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                                .srcAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT)
                                .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                        vkCmdPipelineBarrier(buffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                                VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, bufferBarrier, null);
                        nvkCmdUpdateBuffer(buffer, a, b, d, org.lwjgl.system.MemoryUtil.memAddress(batch.uploads) + c);
                        bufferBarrier.get(0).srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                                .dstAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT);
                        vkCmdPipelineBarrier(buffer, VK_PIPELINE_STAGE_TRANSFER_BIT,
                                VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, null, bufferBarrier, null);
                        break;
                    case MEMORY_BARRIER:
                        if (memoryBarrier == null) {
                            memoryBarrier = VkMemoryBarrier.calloc(1, stack);
                        }
                        memoryBarrier.get(0).sType$Default().srcAccessMask((int) c).dstAccessMask((int) d);
                        vkCmdPipelineBarrier(buffer, (int) a, (int) b, 0, memoryBarrier, null, null);
                        break;
                    case DISPATCH:
                        vkCmdBindPipeline(buffer, VK_PIPELINE_BIND_POINT_COMPUTE, a);
                        if (c != 0) {
                            handle.put(0, c);
                            dynamicOffset.put(0, (int) d);
                            vkCmdBindDescriptorSets(buffer, VK_PIPELINE_BIND_POINT_COMPUTE, b, 0,
                                    handle, d < 0 ? null : dynamicOffset);
                        }
                        vkCmdDispatch(buffer, (int) e, (int) w[p + 6], (int) w[p + 7]);
                        break;
                    case PIPELINE:
                        vkCmdBindPipeline(buffer, VK_PIPELINE_BIND_POINT_GRAPHICS, a);
                        break;
                    case DESCRIPTOR:
                        if (d != 0) {
                            if (pairedSets == null) {
                                pairedSets = stack.mallocLong(2);
                            }
                            pairedSets.put(0, b).put(1, d);
                        } else {
                            handle.put(0, b);
                        }
                        dynamicOffset.put(0, (int) c);
                        vkCmdBindDescriptorSets(buffer, VK_PIPELINE_BIND_POINT_GRAPHICS, a, 0,
                                d == 0 ? handle : pairedSets, c < 0 ? null : dynamicOffset);
                        break;
                    case VERTEX:
                        // Preserve command order and sparse binding slots, but
                        // submit adjacent vertex streams in one native call.
                        vertices.clear();
                        vertexOffsets.clear();
                        vertices.put(b);
                        vertexOffsets.put(c);
                        while (p + WORDS < batch.size && w[p + WORDS] == VERTEX
                                && w[p + WORDS + 1] == a + vertices.position()) {
                            p += WORDS;
                            vertices.put(w[p + 2]);
                            vertexOffsets.put(w[p + 3]);
                        }
                        vkCmdBindVertexBuffers(buffer, (int) a, vertices.flip(), vertexOffsets.flip());
                        break;
                    case INDEX:
                        vkCmdBindIndexBuffer(buffer, a, b, (int) c);
                        break;
                    case VIEWPORT:
                        viewport.get(0).x(f(a)).y(f(b)).width(f(c)).height(f(d)).minDepth(f(e)).maxDepth(f(w[p + 6]));
                        vkCmdSetViewport(buffer, 0, viewport);
                        break;
                    case SCISSOR:
                        scissor.get(0).offset().set((int) a, (int) b);
                        scissor.get(0).extent().set((int) c, (int) d);
                        vkCmdSetScissor(buffer, 0, scissor);
                        break;
                    case DRAW:
                        vkCmdDraw(buffer, (int) a, (int) b, (int) c, (int) e);
                        break;
                    case INDEXED:
                        vkCmdDrawIndexed(buffer, (int) a, (int) b, (int) c, (int) d, (int) e);
                        break;
                    case INDIRECT:
                        if (d == 0) {
                            vkCmdDrawIndexedIndirect(buffer, a, b, (int) c, 20);
                        } else {
                            KHRDrawIndirectCount.vkCmdDrawIndexedIndirectCountKHR(buffer, a, b, d, e, (int) c, 20);
                        }
                        break;
                    case CLEAR:
                        try (MemoryStack clearStack = stack.push()) {
                            int colors = (int) a;
                            int aspects = (int) b;
                            VkClearAttachment.Buffer attachments = VkClearAttachment.calloc(colors + (aspects == 0 ? 0 : 1), clearStack);
                            for (int i = 0; i < colors; i++) {
                                attachments.get(i).aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).colorAttachment(i)
                                        .clearValue().color().float32(0, f(c)).float32(1, f(d)).float32(2, f(e)).float32(3, f(w[p + 6]));
                            }
                            if (aspects != 0) {
                                attachments.get(colors).aspectMask(aspects).clearValue().depthStencil().depth(1).stencil(0);
                            }
                            VkClearRect.Buffer rect = VkClearRect.calloc(1, clearStack);
                            rect.get(0).rect().offset().set((int) w[p + 7], (int) w[p + 8]);
                            rect.get(0).rect().extent().set((int) w[p + 9], (int) w[p + 10]);
                            rect.get(0).layerCount(1);
                            vkCmdClearAttachments(buffer, attachments, rect);
                        }
                        break;
                    default:
                        throw new IllegalStateException("Unknown Vulkan recording operation " + op);
                }
            }
        }
    }

    private static float f(long bits) {
        return Float.intBitsToFloat((int) bits);
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed: " + result);
        }
    }
}
