/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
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

import com.jme3.renderer.rgi.RGIResource;
import com.jme3.renderer.rgi.RGIBuffer;
import com.jme3.renderer.rgi.RGICommands;
import com.jme3.renderer.rgi.RGIGpuResourceRetention;
import com.jme3.renderer.rgi.RGIGpuCompletion;
import com.jme3.renderer.rgi.RGIInterface;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.Objects;

/** Public-resource version ownership; native reclamation stays on GL's thread. */
final class OpenGLResourceRetention implements RGIGpuResourceRetention {
    private static final Entry[] NO_DEPENDENCIES = new Entry[0];
    private final Thread owner;
    private final Thread snapshotProducer;
    private final int maximumVersions;
    private final Consumer<RGIResource> destroy;
    private final RGICommands commandTarget;
    private final IdentityHashMap<RGIResource, Entry> resources = new IdentityHashMap<>();
    // Registration is serialized; published entries own arrays, never these sets.
    private final Set<Entry> registrationClosure = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Entry> registrationDependencies = Collections.newSetFromMap(new IdentityHashMap<>());
    private final ArrayDeque<Entry> retired = new ArrayDeque<>();
    private Entry orderedUpdate;
    private Supplier<OpenGLGpuCompletionTracker> completionTracker;
    private final Set<GpuUse> gpuUses = Collections.newSetFromMap(new IdentityHashMap<>());
    private final IdentityHashMap<RGIGpuCompletion, GpuUse> gpuByToken = new IdentityHashMap<>();
    private int maxGpuUses;
    private int maxGpuReferences;
    private int gpuReferenceCount;
    private GpuUse activeSnapshotExecution;
    private boolean gpuOperation;
    private boolean generationLost;
    private boolean closing;
    private Throwable gpuFailure;

    private static final class Entry {
        final RGIResource resource;
        final boolean needsGpuCompletion;
        Entry[] closure;
        Entry[] dependencies;
        int ownerReferences;
        int directReferences;
        int unscopedReferences;
        int references;
        int gpuReferences;
        boolean destroyRequested;
        boolean retirementQueued;
        // Entries are never recycled. Cached plans can validate membership
        // without looking up every root again under this same registry lock.
        boolean registered = true;
        // Guarded by the registry lock. The token must not reference its scope,
        // otherwise one long-lived resource would keep unrelated holds alive.
        Object cachedScope;
        ScopeHold cachedHold;

        Entry(RGIResource resource) {
            this.resource = resource;
            // Plain uniform values are copied by GL during command execution.
            // They need CPU replay ownership, but have no GPU allocation to fence.
            needsGpuCompletion = !(resource instanceof LegacyRecordingSession.UniformState);
        }
    }

    /** Shared by immutable binding copies; resolved only under the registry lock. */
    static final class BindingPlan {
        private Entry[] roots;
    }

    private static final class GpuUse {
        // A playback cache may keep the token, but must not keep this dependency set.
        final Object bindingEpoch = new Object();
        final Entry[] entries;
        final OpenGLGpuCompletionTracker tracker;
        final OpenGLGpuCompletionTracker.Reservation reservation;
        RecordingScope scope;
        RGIGpuCompletion completion;
        boolean quarantined;

        GpuUse(Entry[] entries, OpenGLGpuCompletionTracker tracker,
                OpenGLGpuCompletionTracker.Reservation reservation, RecordingScope scope) {
            this.entries = entries;
            this.tracker = tracker;
            this.reservation = reservation;
            this.scope = scope;
        }
    }

    OpenGLResourceRetention(Thread owner, Consumer<RGIResource> destroy) {
        this(owner, destroy, null);
    }

    OpenGLResourceRetention(Thread owner, Consumer<RGIResource> destroy, RGICommands commandTarget) {
        this(owner, destroy, commandTarget, null, Integer.MAX_VALUE);
    }

    /**
     * Optional metadata-only producer for immutable recorded versions. Native
     * allocation, completion tracking and reclamation still belong to owner.
     * Producer registration never imports a mutable native object or calls GL.
     * Each registered snapshot owns its direct dependencies until its native
     * destructor succeeds, independently of command-list and GPU references.
     * Dependencies must already be registered, so this graph is acyclic.
     * Heap-only default-uniform snapshots need CPU replay references only:
     * OpenGL consumes those values before returning from their upload. Native
     * programs, textures and buffers still remain fenced through GPU completion.
     *
     * <pre>{@code
     * // 第一步：设备线程创建并安全发布 registry，指定唯一的快照生产线程。
     * OpenGLResourceRetention versions = new OpenGLResourceRetention(
     *         Thread.currentThread(), this::destroyOwnedMirror, device, producer, 4096);
     * // 第二步：生产线程登记不可变版本，录制列表通过同一 registry 持有版本。
     * versions.registerSnapshotVersion(program);
     * versions.registerSnapshotVersion(bindings, program);
     * // 第三步：旧版本不再是当前状态时，生产线程只提出退休请求。
     * versions.retireSnapshotVersion(bindings);
     * // 第四步：CPU/GPU 及父对象持有结束后，设备线程 drain 实际删除并返还名额。
     * versions.drain();
     * }</pre>
     */
    OpenGLResourceRetention(Thread owner, Consumer<RGIResource> destroy, RGICommands commandTarget,
            Thread snapshotProducer, int maximumVersions) {
        if (maximumVersions < 1) {
            throw new IllegalArgumentException("A positive resource-version budget is required");
        }
        this.owner = owner;
        this.destroy = destroy;
        this.commandTarget = commandTarget;
        this.snapshotProducer = snapshotProducer;
        this.maximumVersions = maximumVersions;
    }

    /** Installs lazy completion support without touching the old CPU replay path. */
    synchronized void configureGpuTracking(Supplier<OpenGLGpuCompletionTracker> tracker,
            int maxUses, int maxReferences) {
        checkOwner();
        requireOperational();
        if (maxUses < 1 || maxReferences < 1 || !gpuUses.isEmpty()) {
            throw new IllegalArgumentException("Positive GPU budgets and no active GPU uses are required");
        }
        completionTracker = Objects.requireNonNull(tracker, "tracker");
        maxGpuUses = maxUses;
        maxGpuReferences = maxReferences;
    }

    synchronized void register(RGIResource resource, RGIResource... dependencies) {
        checkOwner();
        registerVersion(resource, dependencies);
    }

    synchronized void registerSnapshotVersion(RGIResource resource, RGIResource... dependencies) {
        checkSnapshotProducer();
        registerVersion(resource, dependencies);
    }

    private void registerVersion(RGIResource resource, RGIResource[] dependencies) {
        requireOperational();
        if (resource == null || resources.containsKey(resource)) {
            throw new IllegalArgumentException("A new public resource is required");
        }
        if (resources.size() >= maximumVersions) {
            throw new IllegalStateException("Resource-version budget exhausted; await owner retirement");
        }
        Entry entry = new Entry(resource);
        if (dependencies.length == 0) {
            entry.dependencies = snapshotProducer == null ? null : NO_DEPENDENCIES;
            entry.closure = new Entry[]{entry};
            resources.put(resource, entry);
            return;
        }
        Set<Entry> closure = registrationClosure;
        Set<Entry> directDependencies = snapshotProducer != null
                ? registrationDependencies : null;
        try {
            closure.add(entry);
            for (RGIResource dependency : dependencies) {
                Entry parent = live(dependency);
                requireRetainable(parent);
                if (directDependencies != null) {
                    directDependencies.add(parent);
                }
                for (Entry member : parent.closure) {
                    requireDependencyAvailable(member);
                    closure.add(member);
                }
            }
            if (snapshotProducer != null) {
                for (Entry dependency : directDependencies) {
                    if (dependency.ownerReferences == Integer.MAX_VALUE) {
                        throw new IllegalStateException("Snapshot dependency owner count overflow");
                    }
                }
                entry.dependencies = directDependencies.toArray(new Entry[0]);
            }
            entry.closure = closure.toArray(new Entry[0]);
            resources.put(resource, entry);
            if (entry.dependencies != null) {
                for (Entry dependency : entry.dependencies) {
                    dependency.ownerReferences++;
                }
            }
        } finally {
            registrationClosure.clear();
            registrationDependencies.clear();
        }
    }

    synchronized boolean contains(RGIResource resource) {
        return resources.containsKey(resource);
    }

    /** Rejects ordinary replay of session mirrors before it can issue native work. */
    synchronized Object requireTrackedExecution(RGIResource resource) {
        checkOwner();
        requireOperational();
        if (resource instanceof LegacyRecordingBackend.DrawBindings) {
            if (activeSnapshotExecution == null || activeSnapshotExecution.scope == null) {
                throw new IllegalStateException("Draw bindings require their active tracked command scope");
            }
            InlineBindings held = activeSnapshotExecution.scope.inlineBindings.get(resource);
            if (held == null || held.references == 0) {
                throw new IllegalStateException("Draw bindings are not owned by this command scope");
            }
            for (Entry root : held.roots) {
                if (!activeSnapshotExecution.scope.holds.containsKey(root)) {
                    throw new IllegalStateException("Draw binding dependencies are not retained");
                }
            }
            return activeSnapshotExecution.bindingEpoch;
        }
        Entry entry = recordingEntry(resource);
        if (snapshotProducer == null || activeSnapshotExecution == null
                || activeSnapshotExecution.scope == null
                || (isInlineDescriptor(resource)
                && activeSnapshotExecution.scope.inlineDescriptors.getOrDefault(resource, 0) == 0)
                || !activeSnapshotExecution.scope.holds.containsKey(entry)) {
            throw new IllegalStateException("Snapshot mirrors require their active tracked command scope");
        }
        return activeSnapshotExecution.bindingEpoch;
    }

    /** Bound holds cannot change during replay; only the device owner changes its epoch. */
    void requireExecutionEpoch(Object epoch) {
        checkOwner();
        requireOperational();
        if (activeSnapshotExecution == null || epoch != activeSnapshotExecution.bindingEpoch) {
            throw new IllegalStateException("Recorded draw state belongs to another GPU execution scope");
        }
    }

    private Entry recordingEntry(RGIResource resource) {
        if (resource instanceof LegacyRecordingBackend.DrawPipeline) {
            LegacyRecordingBackend.DrawPipeline pipeline = (LegacyRecordingBackend.DrawPipeline) resource;
            if (pipeline.owner.session == null || pipeline.owner.session.retention != this) {
                throw new IllegalArgumentException("Draw snapshot belongs to another recording owner");
            }
            // Fixed draw state is consumed on the CPU. Only its program and
            // native dependencies need to survive until GPU completion.
            return live(pipeline.program);
        }
        if (resource instanceof LegacyRenderTargets.Target) {
            LegacyRenderTargets.Target target = (LegacyRenderTargets.Target) resource;
            if (target.inlineRoot != null) {
                if (target.session == null || target.session.retention != this) {
                    throw new IllegalArgumentException("Target snapshot belongs to another recording owner");
                }
                return live(target.inlineRoot);
            }
        }
        return live(resource);
    }

    private static boolean isInlineDescriptor(RGIResource resource) {
        return resource instanceof LegacyRecordingBackend.DrawPipeline
                || resource instanceof LegacyRenderTargets.Target
                && ((LegacyRenderTargets.Target) resource).inlineRoot != null;
    }

    private static final class InlineBindings {
        final Entry[] roots;
        int references;

        InlineBindings(Entry[] roots) {
            this.roots = roots;
        }
    }

    /** One physical CPU hold per scope, with independently releasable logical uses. */
    private static final class ScopeHold {
        // Number of distinct directly held roots whose closure contains this entry.
        int references;
        int directReferences;
        int inlineReferences;
    }

    synchronized void update(RGIResource resource, Runnable mutation) {
        checkOwner();
        requireOperational();
        Entry entry = live(resource);
        if (entry != orderedUpdate) {
            requireRetainable(entry);
            if (entry.references != 0 || entry.gpuReferences != 0) {
                throw new IllegalStateException("Recorded and GPU uses must finish before in-place updates");
            }
        }
        // Keep retain from acquiring this version between validation and upload.
        mutation.run();
    }

    @Override
    public RGIGpuResourceRetention openRecordingScope() {
        return new RecordingScope();
    }

    @Override
    public boolean tryBeginGpuUse(RGIInterface target) {
        throw new IllegalStateException("GPU use requires an independent recording scope");
    }

    @Override
    public RGIGpuCompletion submitGpuUse() {
        throw new IllegalStateException("GPU use requires an independent recording scope");
    }

    @Override
    public void failGpuUse(Throwable cause) {
        throw new IllegalStateException("GPU use requires an independent recording scope");
    }

    @Override
    public void updateBuffer(RGICommands target, RGIBuffer buffer, long offset, ByteBuffer snapshot) {
        throw new IllegalStateException("Recorded uploads require an independent command-list scope");
    }

    private final class RecordingScope implements RGIGpuResourceRetention {
        private static final int MAX_IDLE_HOLDS = 1024;
        private final Object identity = new Object();
        private final IdentityHashMap<RGIResource, Integer> inlineDescriptors = new IdentityHashMap<>();
        private final IdentityHashMap<RGIResource, InlineBindings> inlineBindings = new IdentityHashMap<>();
        private final IdentityHashMap<Entry, ScopeHold> holds = new IdentityHashMap<>();
        private final ArrayDeque<ScopeHold> idleHolds = new ArrayDeque<>();
        private GpuUse activeGpuUse;
        private boolean preparingGpuUse;
        private int gpuHoldCount;

        private ScopeHold findHold(Entry entry) {
            if (entry.cachedScope != identity) {
                entry.cachedHold = holds.get(entry);
                entry.cachedScope = identity;
            }
            return entry.cachedHold;
        }

        private void addHold(Entry entry, ScopeHold hold) {
            holds.put(entry, hold);
            if (entry.needsGpuCompletion) {
                gpuHoldCount++;
            }
            entry.cachedScope = identity;
            entry.cachedHold = hold;
        }

        private void removeHold(Entry entry) {
            ScopeHold removed = holds.remove(entry);
            if (entry.needsGpuCompletion) {
                gpuHoldCount--;
            }
            if (entry.cachedScope == identity) {
                entry.cachedScope = null;
                entry.cachedHold = null;
            }
            // Cached lookups cannot keep a recycled counter record. ScopeHold
            // itself owns no resource, source, scope or native allocation.
            assert removed.references == 0 && removed.directReferences == 0 && removed.inlineReferences == 0;
            if (idleHolds.size() < MAX_IDLE_HOLDS) {
                idleHolds.addLast(removed);
            }
        }

        @Override
        public RGIGpuResourceRetention openRecordingScope() {
            return new RecordingScope();
        }

        @Override
        public void retain(RGIResource resource) {
            synchronized (OpenGLResourceRetention.this) {
                requireCpuOwnershipMutable();
                if (resource instanceof LegacyRecordingBackend.DrawBindings) {
                    retainBindings((LegacyRecordingBackend.DrawBindings) resource);
                    return;
                }
                Entry entry = recordingEntry(resource);
                retainRoot(entry);
                if (isInlineDescriptor(resource)) {
                    inlineDescriptors.put(resource, inlineDescriptors.getOrDefault(resource, 0) + 1);
                    findHold(entry).inlineReferences++;
                }
            }
        }

        @Override
        public void release(RGIResource resource) {
            synchronized (OpenGLResourceRetention.this) {
                requireCpuOwnershipMutable();
                if (resource instanceof LegacyRecordingBackend.DrawBindings) {
                    InlineBindings held = inlineBindings.get(resource);
                    if (held == null || held.references == 0) {
                        throw new IllegalStateException("Draw bindings are not retained by this recording scope");
                    }
                    for (Entry root : held.roots) {
                        releaseInlineRoot(root);
                    }
                    if (--held.references == 0) {
                        inlineBindings.remove(resource);
                    }
                    return;
                }
                Entry entry = recordingEntry(resource);
                if (isInlineDescriptor(resource)
                        && inlineDescriptors.getOrDefault(resource, 0) == 0) {
                    throw new IllegalStateException("Command snapshot is not retained by this recording scope");
                }
                ScopeHold hold = findHold(entry);
                if (hold == null || hold.directReferences == 0) {
                    throw new IllegalStateException("Resource is not retained by this recording scope");
                }
                if (!isInlineDescriptor(resource)
                        && hold.directReferences <= hold.inlineReferences) {
                    throw new IllegalStateException("Native resource is retained only through a draw snapshot");
                }
                if (isInlineDescriptor(resource)) {
                    hold.inlineReferences--;
                    int remaining = inlineDescriptors.get(resource) - 1;
                    if (remaining == 0) {
                        inlineDescriptors.remove(resource);
                    } else {
                        inlineDescriptors.put(resource, remaining);
                    }
                }
                releaseRoot(entry);
            }
        }

        @Override
        public boolean tryReleaseRecordingScope() {
            synchronized (OpenGLResourceRetention.this) {
                requireCpuOwnershipMutable();
                // Each member has one physical hold per scope, regardless of
                // how many draw roots or repeated references depend on it.
                for (var item : holds.entrySet()) {
                    Entry entry = item.getKey();
                    ScopeHold hold = item.getValue();
                    if (hold.directReferences != 0) {
                        entry.directReferences--;
                    }
                    entry.references--;
                    if (entry.cachedScope == identity) {
                        entry.cachedScope = null;
                        entry.cachedHold = null;
                    }
                    hold.references = 0;
                    hold.directReferences = 0;
                    hold.inlineReferences = 0;
                    if (idleHolds.size() < MAX_IDLE_HOLDS) {
                        idleHolds.addLast(hold);
                    }
                    enqueueIfEligible(entry);
                }
                holds.clear();
                gpuHoldCount = 0;
                inlineBindings.clear();
                inlineDescriptors.clear();
                return true;
            }
        }

        private void retainBindings(LegacyRecordingBackend.DrawBindings draw) {
            requireOperational();
            LegacyRecordingBackend.Bindings bindings = draw.snapshot;
            if (bindings.owner.session == null || bindings.owner.session.retention != OpenGLResourceRetention.this) {
                throw new IllegalArgumentException("Draw bindings belong to another recording owner");
            }
            InlineBindings held = inlineBindings.get(draw);
            if (held == null) {
                Entry[] roots = bindings.retentionPlan.roots;
                if (roots == null) {
                    roots = new Entry[bindings.dependencies.length];
                    for (int i = 0; i < roots.length; i++) {
                        roots[i] = live(bindings.dependencies[i]);
                    }
                    bindings.retentionPlan.roots = roots;
                }
                held = new InlineBindings(roots);
            }
            // Cached metadata is not ownership. Recheck deletion/generation on
            // every acquisition, before changing any counts.
            for (Entry root : held.roots) {
                requireRetainable(root);
            }
            int retained = 0;
            try {
                for (Entry root : held.roots) {
                    retainValidatedRoot(root);
                    findHold(root).inlineReferences++;
                    retained++;
                }
            } catch (RuntimeException | Error failure) {
                for (int i = retained - 1; i >= 0; i--) {
                    releaseInlineRoot(held.roots[i]);
                }
                throw failure;
            }
            held.references++;
            inlineBindings.put(draw, held);
        }

        private void releaseInlineRoot(Entry root) {
            findHold(root).inlineReferences--;
            releaseRoot(root);
        }

        private void requireCpuOwnershipMutable() {
            if (preparingGpuUse || activeGpuUse != null) {
                throw new IllegalStateException("CPU holds cannot change during protected GPU replay");
            }
        }

        private void retainRoot(Entry root) {
            requireRetainable(root);
            retainValidatedRoot(root);
        }

        private void retainValidatedRoot(Entry root) {
            ScopeHold direct = findHold(root);
            if (direct != null && direct.directReferences != 0) {
                if (direct.directReferences == Integer.MAX_VALUE) {
                    throw new IllegalStateException("Resource retention count overflow");
                }
                // Snapshot roots own immutable dependency graphs. An existing
                // scoped hold protects the entire closure; public resources may
                // still have separately requested dependency destruction.
                if (snapshotProducer == null || orderedUpdate != null) {
                    for (Entry member : root.closure) {
                        requireDependencyAvailable(member);
                        if (member == orderedUpdate) {
                            throw new IllegalStateException("Cannot acquire a resource during its ordered upload");
                        }
                    }
                }
                direct.directReferences++;
                return;
            }
            // Validate before changing any count. Repeated logical uses share
            // the scope's physical hold, but retain the same deletion checks.
            for (Entry member : root.closure) {
                requireDependencyAvailable(member);
                if (member == orderedUpdate) {
                    throw new IllegalStateException("Cannot acquire a resource during its ordered upload");
                }
                ScopeHold held = findHold(member);
                if ((held == null && member.references == Integer.MAX_VALUE)
                        || (held != null && held.references == Integer.MAX_VALUE)) {
                    throw new IllegalStateException("Resource retention count overflow");
                }
            }
            for (Entry member : root.closure) {
                ScopeHold held = findHold(member);
                if (held == null) {
                    held = idleHolds.pollFirst();
                    if (held == null) {
                        held = new ScopeHold();
                    }
                    addHold(member, held);
                    member.references++;
                }
                held.references++;
            }
            if (findHold(root).directReferences++ == 0) {
                root.directReferences++;
            }
        }

        private void releaseRoot(Entry root) {
            if (--findHold(root).directReferences != 0) {
                return;
            }
            root.directReferences--;
            for (Entry member : root.closure) {
                ScopeHold held = findHold(member);
                if (--held.references == 0) {
                    removeHold(member);
                    member.references--;
                    enqueueIfEligible(member);
                }
            }
        }

        @Override
        public void updateBuffer(RGICommands target, RGIBuffer buffer, long offset, ByteBuffer snapshot) {
            synchronized (OpenGLResourceRetention.this) {
                checkOwner();
                requireOperational();
                if (target == null || target != commandTarget) {
                    throw new IllegalArgumentException("Upload target must belong to this OpenGL device");
                }
                Entry entry = live(buffer);
                int owned = holds.containsKey(entry) ? 1 : 0;
                if (owned == 0 || owned != entry.references) {
                    throw new IllegalStateException("Another recorded batch holds this buffer version");
                }
                int currentGpuUse = activeGpuUse != null ? 1 : 0;
                if (entry.gpuReferences != currentGpuUse) {
                    throw new IllegalStateException("An earlier GPU submission still owns this buffer version");
                }
                if (orderedUpdate != null) {
                    throw new IllegalStateException("Nested recorded uploads are unsupported");
                }
                // Keep all holds intact while authorizing this one ordered write.
                // A pending destroy is valid: this scope acquired its holds earlier.
                orderedUpdate = entry;
                try {
                    target.RGIUpdateBufferResource(buffer, offset, snapshot);
                } finally {
                    orderedUpdate = null;
                }
            }
        }

        @Override
        public boolean tryBeginGpuUse(RGIInterface target) {
            checkOwner();
            Supplier<OpenGLGpuCompletionTracker> trackerFactory;
            synchronized (OpenGLResourceRetention.this) {
                requireOperational();
                requireCpuOwnershipMutable();
                if (snapshotProducer != null && activeSnapshotExecution != null) {
                    throw new IllegalStateException("Nested snapshot GPU replay is not supported");
                }
                if (target == null || target != commandTarget) {
                    throw new IllegalArgumentException("GPU target must belong to this OpenGL device");
                }
                if (completionTracker == null) {
                    throw new UnsupportedOperationException("GPU resource ownership is not configured");
                }
                if (gpuHoldCount > maxGpuReferences) {
                    throw new IllegalArgumentException("This GPU batch cannot fit the resource-reference budget");
                }
                if (gpuUses.size() == maxGpuUses
                        || gpuHoldCount > maxGpuReferences - gpuReferenceCount) {
                    return false;
                }
                preparingGpuUse = true;
                trackerFactory = completionTracker;
            }
            gpuOperation = true;
            OpenGLGpuCompletionTracker tracker = null;
            OpenGLGpuCompletionTracker.Reservation reservation = null;
            boolean installed = false;
            Throwable problem = null;
            try {
                tracker = Objects.requireNonNull(trackerFactory.get(), "completion tracker");
                reservation = tracker.tryReserve();
                if (reservation == null) {
                    return false;
                }
                synchronized (OpenGLResourceRetention.this) {
                    requireOperational();
                    Entry[] dependencies = new Entry[gpuHoldCount];
                    int next = 0;
                    for (Entry entry : holds.keySet()) {
                        if (resources.get(entry.resource) != entry || entry.references == 0
                                || entry.gpuReferences == Integer.MAX_VALUE) {
                            throw new IllegalStateException("Invalid protected resource dependency");
                        }
                        if (entry.needsGpuCompletion) {
                            dependencies[next++] = entry;
                        }
                    }
                    GpuUse use = new GpuUse(dependencies, tracker, reservation, this);
                    gpuUses.add(use);
                    for (Entry entry : dependencies) {
                        entry.gpuReferences++;
                    }
                    gpuReferenceCount += dependencies.length;
                    activeGpuUse = use;
                    if (snapshotProducer != null) {
                        activeSnapshotExecution = use;
                    }
                    installed = true;
                    return true;
                }
            } catch (RuntimeException | Error failure) {
                problem = failure;
                throw failure;
            } finally {
                try {
                    if (!installed && reservation != null) {
                        tracker.cancelReservation(reservation);
                    }
                } catch (RuntimeException | Error cleanup) {
                    if (problem == null) {
                        throw cleanup;
                    } else if (problem != cleanup) {
                        problem.addSuppressed(cleanup);
                    }
                } finally {
                    synchronized (OpenGLResourceRetention.this) {
                        preparingGpuUse = false;
                    }
                    gpuOperation = false;
                }
            }
        }

        @Override
        public RGIGpuCompletion submitGpuUse() {
            checkOwner();
            GpuUse use;
            synchronized (OpenGLResourceRetention.this) {
                use = activeGpuUse;
                if (use == null) {
                    throw new IllegalStateException("No protected GPU replay is active");
                }
            }
            gpuOperation = true;
            try {
                RGIGpuCompletion completion = use.tracker.submitReserved(use.reservation);
                synchronized (OpenGLResourceRetention.this) {
                    use.completion = completion;
                    gpuByToken.put(completion, use);
                    detach(use);
                    if (completion.getStatus() == RGIGpuCompletion.Status.FAILED) {
                        quarantine(use, completion.getFailure());
                    }
                }
                return completion;
            } catch (RuntimeException | Error failure) {
                synchronized (OpenGLResourceRetention.this) {
                    quarantine(use, failure);
                    detach(use);
                }
                // A failed native submission retains its reservation. If the
                // tracker failed before consuming it, quarantine that slot here.
                try {
                    use.tracker.quarantineReservation(use.reservation, failure);
                } catch (RuntimeException | Error cleanup) {
                    if (failure != cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                }
                throw failure;
            } finally {
                gpuOperation = false;
            }
        }

        @Override
        public void failGpuUse(Throwable cause) {
            checkOwner();
            Objects.requireNonNull(cause, "cause");
            GpuUse use;
            synchronized (OpenGLResourceRetention.this) {
                use = activeGpuUse;
                if (use == null) {
                    return;
                }
                quarantine(use, cause);
                detach(use);
            }
            gpuOperation = true;
            try {
                use.tracker.quarantineReservation(use.reservation, cause);
            } finally {
                gpuOperation = false;
            }
        }

        private void detach(GpuUse use) {
            activeGpuUse = null;
            if (activeSnapshotExecution == use) {
                activeSnapshotExecution = null;
            }
            use.scope = null;
        }
    }

    @Override
    public synchronized void retain(RGIResource resource) {
        Entry entry = live(resource);
        retainEntry(entry);
        entry.unscopedReferences++;
    }

    private void retainEntry(Entry entry) {
        requireRetainable(entry);
        // Validate the entire graph first, so a failed retain changes no counters.
        for (Entry member : entry.closure) {
            requireDependencyAvailable(member);
            if (member == orderedUpdate) {
                throw new IllegalStateException("Cannot acquire a resource during its ordered upload");
            }
            if (member.references == Integer.MAX_VALUE) {
                throw new IllegalStateException("Resource retention count overflow");
            }
        }
        for (Entry member : entry.closure) {
            member.references++;
        }
        entry.directReferences++;
    }

    @Override
    public synchronized void release(RGIResource resource) {
        Entry entry = live(resource);
        if (entry.unscopedReferences == 0) {
            throw new IllegalStateException("Resource has no matching unscoped retained use");
        }
        entry.unscopedReferences--;
        releaseEntry(entry);
    }

    private void releaseEntry(Entry entry) {
        entry.directReferences--;
        for (Entry member : entry.closure) {
            member.references--;
            enqueueIfEligible(member);
        }
    }

    private void enqueueIfEligible(Entry entry) {
        if (!generationLost && entry.references == 0 && entry.gpuReferences == 0
                && entry.ownerReferences == 0
                && entry.destroyRequested && !entry.retirementQueued) {
            retired.addLast(entry);
            entry.retirementQueued = true;
        }
    }

    synchronized void requestDestroy(RGIResource resource) {
        checkOwner();
        requestVersionDestruction(resource);
    }

    synchronized void retireSnapshotVersion(RGIResource resource) {
        checkSnapshotProducer();
        requestVersionDestruction(resource);
    }

    private void requestVersionDestruction(RGIResource resource) {
        Entry entry = live(resource);
        requireRetainable(entry);
        entry.destroyRequested = true;
        enqueueIfEligible(entry);
    }

    synchronized void requestClose() {
        checkOwner();
        requireValidGeneration();
        requireUnretained();
        closing = true;
        for (Entry entry : resources.values()) {
            entry.destroyRequested = true;
            enqueueIfEligible(entry);
        }
    }

    /** Seals stopped producers before native retirement, which can fail and need retry. */
    synchronized void sealForClose() {
        checkCanCloseGpuUses();
        closing = true;
    }

    synchronized void invalidate() {
        checkOwner();
        requireUnretained();
        for (Entry entry : resources.values()) {
            entry.registered = false;
        }
        resources.clear();
        retired.clear();
        // An abandoned provider may outlive the driver field in producer code.
        // Never let that provider submit into the replacement context generation.
    }

    private void requireUnretained() {
        if (!gpuUses.isEmpty()) {
            throw new IllegalStateException("GPU resource uses must retire before close or context reset");
        }
        for (Entry entry : resources.values()) {
            if (entry.references != 0 || entry.gpuReferences != 0) {
                throw new IllegalStateException("Recorded resource uses must finish before close or context reset");
            }
        }
    }

    void drain() {
        checkOwner();
        gpuOperation = true;
        try {
            Entry entry;
            while ((entry = firstRetired()) != null) {
                destroy.accept(entry.resource);
                completeRetirement(entry);
            }
        } finally {
            gpuOperation = false;
        }
    }

    private synchronized Entry firstRetired() {
        return generationLost ? null : retired.peekFirst();
    }

    private synchronized void completeRetirement(Entry entry) {
        if (retired.peekFirst() != entry) {
            throw new IllegalStateException("Resource retirement order changed during native deletion");
        }
        retired.removeFirst();
        resources.remove(entry.resource);
        entry.registered = false;
        entry.retirementQueued = false;
        if (entry.dependencies != null) {
            for (Entry dependency : entry.dependencies) {
                dependency.ownerReferences--;
                enqueueIfEligible(dependency);
            }
        }
    }

    /** Called only after the tracker has successfully retired the native sync. */
    void completionRetired(RGIGpuCompletion completion) {
        checkOwner();
        gpuOperation = true;
        try {
            completeGpuRetirement(completion);
        } finally {
            gpuOperation = false;
        }
    }

    private void completeGpuRetirement(RGIGpuCompletion completion) {
        GpuUse use;
        synchronized (this) {
            use = gpuByToken.get(completion);
            if (use == null) {
                return;
            }
        }
        // Do not infer native retirement merely from the public terminal status.
        if (!use.tracker.isRetired(completion)) {
            throw new IllegalStateException("Retire the native completion before releasing GPU resources");
        }
        synchronized (this) {
            if (completion.getStatus() != RGIGpuCompletion.Status.SUCCEEDED) {
                quarantine(use, completion.getFailure());
                return;
            }
            if (use.quarantined) {
                throw new IllegalStateException("Uncertain GPU resource uses require context recovery");
            }
            for (Entry entry : use.entries) {
                entry.gpuReferences--;
                enqueueIfEligible(entry);
            }
            gpuReferenceCount -= use.entries.length;
            gpuByToken.remove(completion);
            gpuUses.remove(use);
        }
    }

    /** Pure preflight before device close mutates any native or CPU resource. */
    synchronized void checkCanCloseGpuUses() {
        checkOwner();
        requireValidGeneration();
        for (Entry entry : resources.values()) {
            if (entry.references != 0) {
                throw new IllegalStateException("CPU command holds must finish before device cleanup");
            }
        }
        for (GpuUse use : gpuUses) {
            if (use.quarantined || use.completion == null
                    || use.completion.getStatus() != RGIGpuCompletion.Status.SUCCEEDED) {
                throw new IllegalStateException("GPU resource uses must succeed before device cleanup");
            }
        }
    }

    /** Retires only already-signaled uses; never polls, waits, or flushes GL. */
    void retireCompletedGpuUses() {
        checkOwner();
        GpuUse[] snapshot;
        synchronized (this) {
            requireValidGeneration();
            snapshot = gpuUses.toArray(new GpuUse[0]);
        }
        gpuOperation = true;
        try {
            for (GpuUse use : snapshot) {
                if (!use.quarantined && use.completion != null
                        && use.completion.getStatus() == RGIGpuCompletion.Status.SUCCEEDED) {
                    use.tracker.retire(use.completion);
                    completeGpuRetirement(use.completion);
                }
            }
        } finally {
            gpuOperation = false;
        }
    }

    /** Checks lifecycle reentry before another context-owned registry is changed. */
    synchronized void checkCanAbandonGeneration() {
        checkOwner();
        if (orderedUpdate != null) {
            throw new IllegalStateException("Cannot reset a context during a recorded upload");
        }
    }

    /**
     * Freezes a lost generation without native calls. CPU lists may still discard
     * their holds, but cannot replay, retain, upload, or delete old native handles.
     * The owner must also abandon the tracker, then invalidate after CPU holds end.
     */
    synchronized void abandonGpuGeneration(Throwable cause) {
        checkCanAbandonGeneration();
        Objects.requireNonNull(cause, "cause");
        generationLost = true;
        if (gpuFailure == null) {
            gpuFailure = cause;
        }
        for (GpuUse use : gpuUses) {
            if (use.scope != null) {
                use.scope.activeGpuUse = null;
                use.scope = null;
            }
            for (Entry entry : use.entries) {
                entry.gpuReferences--;
            }
        }
        gpuUses.clear();
        gpuByToken.clear();
        activeSnapshotExecution = null;
        gpuReferenceCount = 0;
        retired.clear();
        for (Entry entry : resources.values()) {
            entry.destroyRequested = true;
            entry.retirementQueued = false;
        }
    }

    synchronized int gpuUseCount() {
        checkOwner();
        return gpuUses.size();
    }

    synchronized int gpuReferenceCount() {
        checkOwner();
        return gpuReferenceCount;
    }

    private void quarantine(GpuUse use, Throwable cause) {
        use.quarantined = true;
        if (gpuFailure == null) {
            gpuFailure = cause != null ? cause
                    : new IllegalStateException("GPU resource completion failed");
        }
    }

    private void requireOperational() {
        requireValidGeneration();
        if (closing) {
            throw new IllegalStateException("Resource registry is permanently closed to new uses");
        }
    }

    private void requireValidGeneration() {
        if (generationLost || gpuFailure != null) {
            throw new IllegalStateException("GPU resource ownership failed; recover the context", gpuFailure);
        }
    }

    private Entry live(RGIResource resource) {
        Entry entry = resources.get(resource);
        if (entry == null) {
            throw new IllegalArgumentException("Resource is foreign, destroyed, or a legacy import");
        }
        return entry;
    }

    private void requireRetainable(Entry entry) {
        requireOperational();
        if (entry.destroyRequested || !entry.registered) {
            throw new IllegalArgumentException("Resource destruction has already been requested");
        }
    }

    private void requireDependencyAvailable(Entry entry) {
        if (snapshotProducer != null && entry.ownerReferences > 0) {
            requireOperational();
            if (!entry.registered || entry.retirementQueued) {
                throw new IllegalArgumentException("Snapshot dependency was already retired");
            }
        } else {
            requireRetainable(entry);
        }
    }

    private void checkOwner() {
        if (Thread.currentThread() != owner) {
            throw new IllegalStateException("Resource creation and reclamation require the owning GL thread");
        }
        if (gpuOperation) {
            throw new IllegalStateException("Recursive GPU resource operations are not allowed");
        }
    }

    private void checkSnapshotProducer() {
        if (snapshotProducer == null || Thread.currentThread() != snapshotProducer) {
            throw new IllegalStateException("Immutable version metadata belongs to its configured producer");
        }
        if (snapshotProducer == owner) {
            checkOwner();
        }
    }
}
