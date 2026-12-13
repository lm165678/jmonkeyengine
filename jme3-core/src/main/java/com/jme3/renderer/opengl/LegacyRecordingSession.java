/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors may
 *   be used to endorse or promote products derived from this software without
 *   specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.opengl;

import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIResource;
import com.jme3.renderer.rgi.RGIRenderTarget;
import com.jme3.shader.Shader;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One producer's bounded metadata registry. Native cleanup uses the driver's
 * shared completion tracker; this object never creates a second GPU tracker.
 * Byte credits return only after successful owner destruction. Registration
 * failure is explicit backpressure: drain completed work and retry outside a
 * failed recording; the producer never waits for GPU work while holding a lock.
 * Collected sources are retired from reference-queue notifications; beginning
 * a frame does not traverse every resident resource. Failed retirement requests
 * remain available for retry independently of source collection.
 * Producer pins share immutable dependency plans. Each node holds its source
 * only while at least one producer pin exists; plans alone retain no sources.
 */
final class LegacyRecordingSession implements OpenGLContextResourceOwner {
    enum Kind { PROGRAM, INPUT, IMAGE, GPU_IMAGE, UBO, UNIFORM, LAYOUT, SAMPLER, TRANSIENT, READBACK, STORAGE_BUFFER, VERTEX_BUFFER, ASYNC_READBACK }

    /** Playback-wide limits shared by every session, rather than multiplied per producer. */
    static final class Budget {
        private final long[] bytes = new long[Kind.values().length];
        private final int[] counts = new int[Kind.values().length];
        private final int[] limits = {64, 1024, 128, 128, 1024, 65536, 256, 2048, 65536, 16, 1024, 4096, 1024};
        private final long[] maximumBytes = new long[Kind.values().length];

        Budget(long maximumVertexBytes, long maximumImageBytes, int maximumImageVersions) {
            java.util.Arrays.fill(maximumBytes, 64 * 1024 * 1024L);
            maximumBytes[Kind.INPUT.ordinal()] = maximumVertexBytes;
            maximumBytes[Kind.VERTEX_BUFFER.ordinal()] = maximumVertexBytes;
            maximumBytes[Kind.IMAGE.ordinal()] = maximumImageBytes;
            limits[Kind.IMAGE.ordinal()] = maximumImageVersions;
        }

        private static int pool(Kind kind) {
            return (kind == Kind.GPU_IMAGE ? Kind.IMAGE : kind).ordinal();
        }

        synchronized long remaining(Kind kind) {
            int index = pool(kind);
            return maximumBytes[index] - bytes[index];
        }

        synchronized long used(Kind kind) {
            return bytes[pool(kind)];
        }

        synchronized int count(Kind kind) {
            return counts[pool(kind)];
        }

        synchronized void reserve(Kind kind, long size) {
            int index = pool(kind);
            if (size < 0 || size > maximumBytes[index] - bytes[index] || counts[index] >= limits[index]) {
                throw new IllegalStateException("Legacy live resource budget exhausted for " + kind
                        + ": requestedBytes=" + size + ", residentBytes=" + bytes[index]
                        + ", maximumBytes=" + maximumBytes[index] + ", versions=" + counts[index]
                        + ", maximumVersions=" + limits[index] + "; drain completed versions before retrying");
            }
            bytes[index] += size;
            counts[index]++;
        }

        synchronized void refund(Kind kind, long size) {
            int index = pool(kind);
            bytes[index] -= size;
            counts[index]--;
        }
    }

    /** Heap-only payload retained through CPU replay; GL consumes its uploaded values synchronously. */
    static final class UniformState implements RGIResource {
        final LegacyUniformSnapshot values;
        int cachedReferences;

        UniformState(LegacyUniformSnapshot values) {
            this.values = values;
        }
    }

    private static final class OutputLease implements RGIRenderTarget {
        final LegacyRenderTargets.Output output;

        OutputLease(LegacyRenderTargets.Output output) {
            this.output = output;
        }
    }

    private static final class NodeParts {
        final Set<RGIResource> parents = ConcurrentHashMap.newKeySet();
    }

    private static final class SourceReference extends WeakReference<Object> {
        final Node node;

        SourceReference(Object source, ReferenceQueue<Object> queue, Node node) {
            super(source, queue);
            this.node = node;
        }
    }

    private static final class Node {
        final RGIResource resource;
        final SourceReference source;
        final Kind kind;
        final long bytes;
        final RGIResource[] dependencies;
        final NodeParts parts;
        final Set<RGIResource> parents;
        final AtomicBoolean retired = new AtomicBoolean();
        volatile boolean registered;
        int producerPins;
        Object producerSource;
        boolean retirementRequested;
        // Producer-only plans contain immutable node identities, never pooled metadata.
        Node[] pinClosure;

        Node(NodeParts parts, RGIResource resource, Object source, Kind kind, long bytes,
                RGIResource[] dependencies, ReferenceQueue<Object> sourceQueue) {
            this.parts = parts;
            parents = parts.parents;
            this.resource = resource;
            this.source = source == null ? null : new SourceReference(source, sourceQueue, this);
            this.kind = kind;
            this.bytes = bytes;
            this.dependencies = dependencies;
        }
    }

    final Thread producer;
    final OpenGLResourceRetention retention;
    final LegacyProfilingQueries profiling;
    final java.util.Set<LegacySdsmService> sdsmServices = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final LegacyRecordingPlayback playback;
    private final OpenGLDrv driver;
    private final Budget budget;
    private final Map<RGIResource, Node> nodes = new ConcurrentHashMap<>();
    private final ReferenceQueue<Object> collectedSources = new ReferenceQueue<>();
    private final LegacyRecordingBackend.WeakIdentityMap<com.jme3.util.NativeObject, DisposalNotice> disposalObservers =
            new LegacyRecordingBackend.WeakIdentityMap<>(16384);
    private final java.util.concurrent.ConcurrentLinkedQueue<DisposalNotice> disposedSources =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    private volatile boolean pendingDisposals;
    private final Set<Node> retirementRetries = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<RGICommandList, Boolean> lists = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<LegacyRenderTargets.Output, OutputLease> outputLeases = new IdentityHashMap<>();
    // Producer-only traversal scratch; published plans own immutable node arrays.
    private final Set<RGIResource> pinVisited = Collections.newSetFromMap(new IdentityHashMap<>());
    // Recycle only empty bookkeeping, never records that carry resource payloads.
    // Producer adoption avoids changing a local traversal's parent set mid-loop.
    private final java.util.concurrent.ArrayBlockingQueue<NodeParts> returnedNodes =
            new java.util.concurrent.ArrayBlockingQueue<>(256);
    private final java.util.ArrayDeque<NodeParts> nodePool = new java.util.ArrayDeque<>();
    private volatile boolean lost;
    private volatile boolean stopped;
    private volatile boolean closed;
    private boolean attached;

    private void drainReturnedNodes() {
        NodeParts node;
        while ((node = returnedNodes.poll()) != null) {
            if (!stopped && !closed && !lost && nodePool.size() < 256) {
                nodePool.addFirst(node);
            }
        }
    }

    LegacyRecordingSession(LegacyRecordingPlayback playback, OpenGLDrv driver, Thread producer, Budget budget) {
        this.playback = playback;
        this.driver = driver;
        this.producer = java.util.Objects.requireNonNull(producer, "producer");
        this.budget = budget;
        retention = driver.createLegacyResourceRetention(this, producer, 65536);
        profiling = new LegacyProfilingQueries(producer, Thread.currentThread(),
                new LegacyProfilingQueries.Bridge() {
                    public int create() {
                        return driver.RGIGenerateProfilingTasks(1)[0];
                    }
                    public void begin(int id) {
                        driver.RGIStartProfiling(id);
                    }
                    public void end() {
                        driver.RGIStopProfiling();
                    }
                    public boolean available(int id) {
                        return driver.RGIIsTaskResultAvailable(id);
                    }
                    public long time(int id) {
                        return driver.RGIGetProfilingTime(id);
                    }
                    public void delete(int id) {
                        driver.RGIDeleteProfilingTasks(id);
                    }
                    public boolean consumeDisjoint() {
                        return driver.RGIIsGpuTimingDisjoint();
                    }
                }, driver.RGIGetCaps().contains(com.jme3.renderer.Caps.GpuTimerQuery), 4096, 4096);

    }

    void attachProducer() {
        checkProducer();
        if (attached) {
            throw new IllegalStateException("A recording session has one producer adapter");
        }
        attached = true;
    }

    private void checkProducer() {
        if (Thread.currentThread() != producer || stopped || closed || lost) {
            throw new IllegalStateException("Session metadata belongs to its active producer");
        }
    }

    RGICommandList newCommandList() {
        checkProducer();
        RGICommandList list = new RGICommandList(retention);
        lists.put(list, Boolean.TRUE);
        return list;
    }

    void requireList(RGICommandList list) {
        checkProducer();
        if (!lists.containsKey(list)) {
            throw new IllegalArgumentException("Session recording requires its retained command-list factory");
        }
    }

    boolean live(RGIResource resource) {
        Node node = nodes.get(resource);
        return node != null && !node.retired.get();
    }

    private final class DisposalNotice implements java.util.function.Consumer<com.jme3.util.NativeObject> {
        final WeakReference<com.jme3.util.NativeObject> source;
        final AtomicBoolean pending = new AtomicBoolean();

        DisposalNotice(com.jme3.util.NativeObject source) {
            this.source = new WeakReference<>(source);
        }

        @Override
        public void accept(com.jme3.util.NativeObject ignored) {
            if (!stopped && !closed && !lost && pending.compareAndSet(false, true)) {
                disposedSources.add(this);
                pendingDisposals = true;
            }
        }

        void detach() {
            com.jme3.util.NativeObject object = source.get();
            if (object != null) {
                object.removeDisposeListener(this);
            }
        }
    }

    void observeDisposal(Object source) {
        checkProducer();
        if (!(source instanceof com.jme3.util.NativeObject)) {
            return;
        }
        com.jme3.util.NativeObject object = (com.jme3.util.NativeObject) source;
        if (disposalObservers.get(object) == null) {
            DisposalNotice notice = new DisposalNotice(object);
            object.addDisposeListener(notice);
            try {
                disposalObservers.put(object, notice);
            } catch (RuntimeException | Error failure) {
                object.removeDisposeListener(notice);
                throw failure;
            }
        }
    }

    boolean hasDisposedSources() {
        return pendingDisposals;
    }

    com.jme3.util.NativeObject pollDisposedSource() {
        checkProducer();
        DisposalNotice notice;
        while ((notice = disposedSources.poll()) != null) {
            notice.pending.set(false);
            com.jme3.util.NativeObject object = notice.source.get();
            if (object != null) {
                // A later capture installs a fresh observer for a reused source.
                disposalObservers.remove(object);
                notice.detach();
                return object;
            }
        }
        pendingDisposals = false;
        // A disposal can race the empty poll; never lose its wakeup.
        if (!disposedSources.isEmpty()) {
            pendingDisposals = true;
        }
        return null;
    }

    /** Producer-side explicit deletion includes historical versions and their dependent views. */
    Set<RGIResource> versionsForSource(Object source) {
        checkProducer();
        Set<RGIResource> result = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Node node : nodes.values()) {
            if (node.source != null && node.source.get() == source) {
                result.add(node.resource);
            }
        }
        includeDependents(result);
        return result;
    }

    void includeDependents(Set<RGIResource> resources) {
        checkProducer();
        ArrayList<RGIResource> pending = new ArrayList<>(resources);
        for (int i = 0; i < pending.size(); i++) {
            Node node = nodes.get(pending.get(i));
            if (node != null) {
                for (RGIResource parent : node.parents) {
                    if (resources.add(parent)) {
                        pending.add(parent);
                    }
                }
            }
        }
    }

    boolean isLost() {
        return lost;
    }

    /** Immutable traversal metadata; ownership is acquired separately on every use. */
    final class PinPlan {
        private final Node[] members;

        private PinPlan(Node[] members) {
            this.members = members;
        }

        ProducerPin acquire() {
            checkProducer();
            return acquireMembers(members);
        }
    }

    PinPlan planPins(RGIResource[] resources) {
        checkProducer();
        ArrayList<Node> members = new ArrayList<>();
        try {
            for (RGIResource resource : resources) {
                collectPinClosure(pinNode(resource), members);
            }
            return new PinPlan(members.toArray(new Node[0]));
        } finally {
            pinVisited.clear();
        }
    }

    /** Producer state owns its dependency closure until a slot is replaced. */
    final class ProducerPin implements AutoCloseable {
        private Node[] members;
        private boolean released;
        private Node leaf;

        private ProducerPin(Node leaf) {
            this.leaf = leaf;
        }

        private ProducerPin(Node[] members) {
            this.members = members;
        }

        @Override
        public void close() {
            if (Thread.currentThread() != producer) {
                throw new IllegalStateException("Producer state must be released by its producer");
            }
            if (released) {
                return;
            }
            released = true;
            if (leaf != null) {
                Node retained = leaf;
                removeProducerPin(retained);
                try {
                    if (!lost && retained.producerPins == 0 && retained.retirementRequested) {
                        retire(retained.resource);
                    }
                } finally {
                    leaf = null;
                }
                return;
            }
            for (Node node : members) {
                removeProducerPin(node);
            }
            Throwable failure = null;
            try {
                if (!lost) {
                    for (Node node : members) {
                        if (node.producerPins == 0 && node.retirementRequested) {
                            try {
                                retire(node.resource);
                            } catch (RuntimeException | Error problem) {
                                if (failure == null) {
                                    failure = problem;
                                } else if (failure != problem) {
                                    failure.addSuppressed(problem);
                                }
                            }
                        }
                    }
                }
            } finally {
                members = null;
            }
            if (failure instanceof Error) {
                throw (Error) failure;
            }
            if (failure != null) {
                throw (RuntimeException) failure;
            }
        }
    }

    /** A leaf needs no traversal buffers or temporary one-element varargs array. */
    ProducerPin pin(RGIResource resource) {
        checkProducer();
        Node node = pinNode(resource);
        if (node.dependencies.length != 0) {
            if (node.pinClosure == null) {
                ArrayList<Node> closure = new ArrayList<>();
                try {
                    collectPinClosure(node, closure);
                    node.pinClosure = closure.toArray(new Node[0]);
                } finally {
                    pinVisited.clear();
                }
            }
            return acquireMembers(node.pinClosure);
        }
        requirePinMember(node);
        ProducerPin pin = new ProducerPin(node);
        addProducerPin(node);
        return pin;
    }

    ProducerPin pin(RGIResource... resources) {
        if (resources.length == 1) {
            return pin(resources[0]);
        }
        return planPins(resources).acquire();
    }

    private ProducerPin acquireMembers(Node[] members) {
        // Validate the entire plan before acquiring anything. Cached metadata
        // cannot revive a retired version, including a re-registered handle.
        for (Node node : members) {
            requirePinMember(node);
        }
        ProducerPin pin = new ProducerPin(members);
        for (Node node : members) {
            addProducerPin(node);
        }
        return pin;
    }

    private Node pinNode(RGIResource resource) {
        Node node = nodes.get(resource);
        if (node == null || node.retired.get()) {
            throw new IllegalArgumentException("Producer state references a retired version");
        }
        return node;
    }

    private void collectPinClosure(Node node, ArrayList<Node> closure) {
        if (!pinVisited.add(node.resource)) {
            return;
        }
        closure.add(node);
        for (RGIResource dependency : node.dependencies) {
            collectPinClosure(pinNode(dependency), closure);
        }
    }

    private static void requirePinMember(Node node) {
        if (node.retired.get()) {
            throw new IllegalArgumentException("Producer state references a retired version");
        }
        if (node.producerPins == Integer.MAX_VALUE) {
            throw new IllegalStateException("Producer pin count overflow");
        }
    }

    private static void addProducerPin(Node node) {
        if (node.producerPins++ == 0 && node.source != null) {
            node.producerSource = node.source.get();
        }
    }

    private static void removeProducerPin(Node node) {
        if (--node.producerPins == 0) {
            node.producerSource = null;
        }
    }

    long remaining(Kind kind) {
        return budget.remaining(kind);
    }

    long used(Kind kind) {
        return budget.used(kind);
    }

    int count(Kind kind) {
        return budget.count(kind);
    }

    void register(RGIResource resource, Object source, Kind kind, long bytes, RGIResource... dependencies) {
        checkProducer();
        observeDisposal(source);
        drainReturnedNodes();
        NodeParts parts = nodePool.pollFirst();
        if (parts == null) {
            parts = new NodeParts();
        }
        Node node = new Node(parts, resource, source, kind, bytes, dependencies.clone(), collectedSources);
        budget.reserve(kind, bytes);
        Node previous;
        try {
            previous = nodes.putIfAbsent(resource, node);
        } catch (RuntimeException | Error failure) {
            budget.refund(kind, bytes);
            throw failure;
        }
        if (previous != null) {
            budget.refund(kind, bytes);
            throw new IllegalArgumentException("A version is already registered in this session");
        }
        try {
            retention.registerSnapshotVersion(resource, dependencies);
            node.registered = true;
            if (lost) {
                // Registration finished just before provider freeze. It cannot
                // have been published or acquired a native mirror yet.
                releaseRecord(resource);
                throw new IllegalStateException("Recording context was lost during registration");
            }
            for (RGIResource dependency : dependencies) {
                Node parent = nodes.get(dependency);
                if (parent != null) {
                    parent.parents.add(resource);
                }
            }
        } catch (RuntimeException | Error failure) {
            if (!node.registered) {
                if (nodes.remove(resource, node)) {
                    budget.refund(kind, bytes);
                }
            } else if (!lost && nodes.get(resource) == node) {
                // Native registry ownership already exists. Keep its budget and
                // metadata even if dependency bookkeeping cannot finish.
                node.retired.set(true);
                try {
                    retention.retireSnapshotVersion(resource);
                } catch (RuntimeException | Error cleanup) {
                    if (cleanup != failure) {
                        failure.addSuppressed(cleanup);
                    }
                }
            }
            throw failure;
        }
    }

    RGIResource outputLease(LegacyRenderTargets.Output output) {
        checkProducer();
        OutputLease lease;
        synchronized (outputLeases) {
            if (!output.active) {
                throw new IllegalStateException("Caller-owned output epoch is retired");
            }
            lease = outputLeases.get(output);
        }
        if (lease == null || !live(lease)) {
            lease = new OutputLease(output);
            register(lease, output, Kind.TRANSIENT, 0);
            synchronized (outputLeases) {
                if (output.active) {
                    outputLeases.put(output, lease);
                    return lease;
                }
            }
            retire(lease);
            throw new IllegalStateException("Caller-owned output epoch retired during capture");
        }
        return lease;
    }

    /** Retires metadata only; the surface and its native storage remain caller-owned. */
    void retireOutputOnDevice(LegacyRenderTargets.Output output) {
        playback.checkSessionOwnerIdle();
        OutputLease lease;
        synchronized (outputLeases) {
            lease = outputLeases.remove(output);
        }
        if (lease != null && !lost && !closed) {
            retireOnDevice(lease);
        }
    }

    private void retireOnDevice(RGIResource resource) {
        Node node = nodes.get(resource);
        if (node == null || !node.retired.compareAndSet(false, true)) {
            return;
        }
        for (RGIResource parent : new ArrayList<>(node.parents)) {
            retireOnDevice(parent);
        }
        retention.requestDestroy(resource);
    }

    void sweepWeakSources() {
        checkProducer();
        drainReturnedNodes();
        if (!retirementRetries.isEmpty()) {
            for (Node node : new ArrayList<>(retirementRetries)) {
                if (nodes.get(node.resource) == node) {
                    retire(node.resource);
                } else {
                    retirementRetries.remove(node);
                }
            }
        }
        SourceReference source;
        while ((source = (SourceReference) collectedSources.poll()) != null) {
            // A queued notification may outlive deletion and re-registration
            // of the same handle. It can retire only its original record.
            if (nodes.get(source.node.resource) == source.node) {
                retire(source.node.resource);
            }
        }
    }

    void retire(RGIResource resource) {
        checkProducer();
        Node node = nodes.get(resource);
        if (node == null || node.retired.get()) {
            retirementRetries.remove(node);
            return;
        }
        node.retirementRequested = true;
        if (node.producerPins != 0 || !node.retired.compareAndSet(false, true)) {
            return;
        }
        try {
            for (RGIResource parent : new ArrayList<>(node.parents)) {
                retire(parent);
            }
            retention.retireSnapshotVersion(resource);
            retirementRetries.remove(node);
        } catch (RuntimeException | Error failure) {
            // Metadata preflight failure leaves the request available for a
            // later sweep/close retry. Already retired parents remain retired.
            node.retired.set(false);
            retirementRetries.add(node);
            throw failure;
        }
    }

    /** Ticket close is idempotent after producer stop or context cleanup, and never invokes GL. */
    void retireReadback(RGIResource resource) {
        if (Thread.currentThread() != producer) {
            throw new IllegalStateException("Readback belongs to its requesting producer");
        }
        if (!stopped && !closed && !lost) {
            retire(resource);
        }
    }

    boolean canRecycleAllocations() {
        return !stopped && !closed && !lost;
    }

    void producerStopped() {
        if (Thread.currentThread() != producer) {
            throw new IllegalStateException("Only the producer may publish its stop");
        }
        if (stopped) {
            return;
        }
        profiling.closeProducer();
        disposalObservers.forEachValue(DisposalNotice::detach);
        disposalObservers.clear();
        disposedSources.clear();
        pendingDisposals = false;
        drainReturnedNodes();
        nodePool.clear();
        if (lost) {
            retirementRetries.clear();
            synchronized (outputLeases) {
                outputLeases.clear();
            }
            stopped = true;
            return;
        }
        for (Node node : new ArrayList<>(nodes.values())) {
            retire(node.resource);
        }
        retirementRetries.clear();
        synchronized (outputLeases) {
            outputLeases.clear();
        }
        stopped = true;
    }

    @Override
    public void checkCanClose() {
        playback.checkSessionOwnerIdle();
        if (!stopped) {
            throw new IllegalStateException("Stop and publish the producer before closing its resource owner");
        }
    }

    @Override
    public void destroyResource(RGIResource resource) {
        playback.destroySessionResource(this, resource);
        releaseRecord(resource);
    }

    private void releaseRecord(RGIResource resource) {
        Node node = nodes.remove(resource);
        if (node != null) {
            if (node.source != null) {
                node.source.clear();
            }
            for (RGIResource dependency : node.dependencies) {
                Node child = nodes.get(dependency);
                if (child != null) {
                    child.parents.remove(resource);
                }
            }
            budget.refund(node.kind, node.bytes);
            // No producer pin or dependent may still observe recycled metadata.
            if (node.producerPins == 0 && node.parents.isEmpty()) {
                if (!stopped && !closed && !lost) {
                    returnedNodes.offer(node.parts);
                }
            }
        }
    }

    @Override
    public void closeResources() {
        profiling.finishDeviceCleanup();
        playback.finishSessionCleanup(this, false);
        closed = true;
        nodePool.clear();
        returnedNodes.clear();
        clearSourceNotifications();
        playback.sessionClosed(this);
    }

    @Override
    public void checkCanAbandon() {
        playback.checkSessionOwnerIdle();
    }

    @Override
    public void abandonResources() {
        lost = true;
        profiling.abandonContext();
        for (Node node : new ArrayList<>(nodes.values())) {
            if (node.registered) {
                playback.abandonSessionResource(this, node.resource);
                releaseRecord(node.resource);
            }
        }
        playback.finishSessionCleanup(this, true);
        clearSourceNotifications();
        closed = true;
        playback.sessionClosed(this);
    }

    void closeOnDevice() {
        driver.closeLegacyResourceOwner(this);
    }

    private void clearSourceNotifications() {
        while (collectedSources.poll() != null) {
            // Terminal cleanup has already retired or abandoned these records.
        }
    }
}
