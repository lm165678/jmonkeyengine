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

import com.jme3.renderer.Caps;
import com.jme3.renderer.rgi.RGICommandContext;
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIGpuCompletion;
import com.jme3.renderer.rgi.RGIGpuResourceRetention;
import com.jme3.renderer.rgi.RGIResource;
import com.jme3.renderer.rgi.RGIVertexInput;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.util.BufferUtils;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OpenGLLegacyResourceOwnerLifecycleTest {
    private Recording gl;
    private OpenGLDrv driver;
    private int playbackCalls;
    private RGICommandContext playback;

    @BeforeEach
    void initialize() {
        gl = new Recording();
        GLRenderer renderer = new GLRenderer(gl.proxy(GL4.class), gl.proxy(GLExt.class),
                gl.proxy(GLFbo.class));
        renderer.initialize();
        renderer.getCaps().add(Caps.OpenGL43);
        renderer.getCaps().add(Caps.UniformBufferObject);
        driver = (OpenGLDrv) renderer.getRGI();
        playback = (RGICommandContext) Proxy.newProxyInstance(RGICommandContext.class.getClassLoader(),
                new Class<?>[]{RGICommandContext.class}, (proxy, method, args) -> {
                    playbackCalls++;
                    return null;
                });
    }

    @Test
    void oneTrackerRetiresNativeFenceOnceAndNotifiesOnlyItsOwningRegistry() {
        Owner first = owner();
        Owner second = owner();
        OpenGLResourceRetention ordinary = (OpenGLResourceRetention) driver.RGIGetResourceRetention();
        RGIVertexInput explicitInput = driver.RGICreateVertexInput(new RGIVertexInput.Descriptor(null, null, 0));
        RGICommandList firstList = record(first);
        RGICommandList secondList = record(second);
        RGICommandList explicitList = record(ordinary, explicitInput);
        RGIGpuCompletion firstToken = firstList.tryExecuteTrackedResources(driver, playback);
        RGIGpuCompletion secondToken = secondList.tryExecuteTrackedResources(driver, playback);
        RGIGpuCompletion explicitToken = explicitList.tryExecuteTrackedResources(driver, playback);
        first.retention.retireSnapshotVersion(first.input);
        second.retention.retireSnapshotVersion(second.input);
        finish(firstToken);
        driver.RGIRetireGpuCompletion(firstToken);
        assertEquals(1, gl.deletedFences);
        assertEquals(0, first.retention.gpuUseCount());
        assertEquals(1, second.retention.gpuUseCount());
        assertEquals(1, ordinary.gpuUseCount());
        driver.RGIPostFrame();
        assertEquals(List.of(first.input), first.destroyed);
        assertTrue(second.destroyed.isEmpty());
        finish(secondToken);
        finish(explicitToken);
        driver.closeLegacyResourceOwner(first);
        driver.closeLegacyResourceOwner(second);
        driver.RGICloseResourceCommands();
        assertEquals(3, gl.deletedFences);
    }

    @Test
    void failedNativeFenceRetirementDoesNotReleaseAnyProviderBeforeRetry() {
        Owner owner = owner();
        RGIGpuCompletion token = record(owner).tryExecuteTrackedResources(driver, playback);
        owner.retention.retireSnapshotVersion(owner.input);
        gl.waitResult = GL4.GL_ALREADY_SIGNALED;
        driver.RGIPollGpuCompletion(token);
        gl.failDelete = true;
        assertThrows(IllegalStateException.class, () -> driver.RGIRetireGpuCompletion(token));
        assertEquals(1, owner.retention.gpuUseCount());
        driver.RGIPostFrame();
        assertTrue(owner.destroyed.isEmpty());
        gl.failDelete = false;
        driver.RGIRetireGpuCompletion(token);
        driver.RGIRetireGpuCompletion(token);
        driver.RGIPostFrame();
        assertEquals(1, gl.deletedFences);
        assertEquals(List.of(owner.input), owner.destroyed);
        driver.RGICloseResourceCommands();
    }

    @Test
    void singleOwnerCloseLeavesOtherOwnersPendingTokenAndRegistryUsable() {
        Owner first = owner();
        Owner second = owner();
        RGIGpuCompletion pending = record(second).tryExecuteTrackedResources(driver, playback);
        driver.closeLegacyResourceOwner(first);
        assertEquals(1, first.closed);
        assertEquals(0, second.closed);
        assertEquals(RGIGpuCompletion.Status.PENDING, pending.getStatus());
        assertThrows(IllegalStateException.class, () -> first.retention.registerSnapshotVersion(new RGIVertexInput() { }));
        second.retention.registerSnapshotVersion(new RGIVertexInput() { });
        finish(pending);
        driver.RGICloseResourceCommands();
        assertEquals(1, second.closed);
    }

    @Test
    void everyClosePreflightRunsBeforeAnyOwnerOrDefaultProviderIsSealed() {
        Owner first = owner();
        Owner second = owner();
        OpenGLResourceRetention ordinary = (OpenGLResourceRetention) driver.RGIGetResourceRetention();
        driver.RGICreateVertexInput(new RGIVertexInput.Descriptor(null, null, 0));
        second.stopped = false;
        assertThrows(IllegalStateException.class, driver::RGICloseResourceCommands);
        assertEquals(0, first.closed);
        assertEquals(0, second.closed);
        assertTrue(first.destroyed.isEmpty());
        first.retention.registerSnapshotVersion(new RGIVertexInput() { });
        driver.RGICreateVertexInput(new RGIVertexInput.Descriptor(null, null, 0));
        second.stopped = true;
        RGICommandList held = record(second);
        assertThrows(IllegalStateException.class, driver::RGICloseResourceCommands);
        first.retention.registerSnapshotVersion(new RGIVertexInput() { });
        held.discard();
        driver.RGICloseResourceCommands();
        assertEquals(1, first.closed);
        assertEquals(1, second.closed);
    }

    @Test
    void allRegistriesAreSealedBeforeTheFirstDestructorRuns() {
        Owner first = owner();
        Owner second = owner();
        OpenGLResourceRetention ordinary = (OpenGLResourceRetention) driver.RGIGetResourceRetention();
        Runnable checkSealed = () -> {
            assertThrows(IllegalStateException.class,
                    () -> first.retention.registerSnapshotVersion(new RGIVertexInput() { }));
            assertThrows(IllegalStateException.class,
                    () -> second.retention.registerSnapshotVersion(new RGIVertexInput() { }));
            assertThrows(IllegalStateException.class, () -> ordinary.register(new RGIVertexInput() { }));
        };
        first.onDestroy = checkSealed;
        second.onDestroy = checkSealed;
        driver.RGICloseResourceCommands();
        assertEquals(1, first.closed);
        assertEquals(1, second.closed);
    }

    @Test
    void partialCloseFailureKeepsOldProvidersSealedAndCleanupCanRetry() {
        Owner owner = owner();
        owner.failClose = true;
        assertThrows(IllegalStateException.class, driver::RGICloseResourceCommands);
        assertEquals(1, owner.destroyed.size());
        assertThrows(IllegalStateException.class, () -> owner.retention.registerSnapshotVersion(new RGIVertexInput() { }));
        assertThrows(IllegalStateException.class, driver::RGIGetResourceRetention);
        assertThrows(IllegalStateException.class, driver::RGISubmitGpuCompletion);
        assertThrows(IllegalStateException.class, () -> driver.createLegacyResourceRetention(
                new Owner(), Thread.currentThread(), 8));
        owner.failClose = false;
        driver.RGICloseResourceCommands();
        assertEquals(1, owner.destroyed.size());
        assertEquals(1, owner.closed);
        assertThrows(IllegalStateException.class,
                () -> owner.retention.openRecordingScope().tryBeginGpuUse(driver));
        Owner replacement = owner();
        driver.closeLegacyResourceOwner(replacement);
        driver.RGICloseResourceCommands();
    }

    @Test
    void pendingGpuPreflightLeavesAllRegistriesOpenAndUnchanged() {
        Owner owner = owner();
        RGIGpuCompletion token = record(owner).tryExecuteTrackedResources(driver, playback);
        assertThrows(IllegalStateException.class, driver::RGICloseResourceCommands);
        owner.retention.registerSnapshotVersion(new RGIVertexInput() { });
        assertEquals(0, owner.closed);
        assertTrue(owner.destroyed.isEmpty());
        finish(token);
        driver.RGICloseResourceCommands();
    }

    @Test
    void failingNativeRetirementDuringCloseHasAlreadySealedEveryProvider() {
        Owner first = owner();
        Owner second = owner();
        OpenGLResourceRetention ordinary = (OpenGLResourceRetention) driver.RGIGetResourceRetention();
        RGIGpuCompletion token = record(first).tryExecuteTrackedResources(driver, playback);
        gl.waitResult = GL4.GL_ALREADY_SIGNALED;
        driver.RGIPollGpuCompletion(token);
        gl.failDelete = true;
        assertThrows(IllegalStateException.class, driver::RGICloseResourceCommands);
        assertThrows(IllegalStateException.class,
                () -> first.retention.registerSnapshotVersion(new RGIVertexInput() { }));
        assertThrows(IllegalStateException.class,
                () -> second.retention.registerSnapshotVersion(new RGIVertexInput() { }));
        assertThrows(IllegalStateException.class, () -> ordinary.register(new RGIVertexInput() { }));
        assertEquals(1, first.retention.gpuUseCount());
        assertTrue(first.destroyed.isEmpty());
        assertTrue(second.destroyed.isEmpty());
        gl.failDelete = false;
        driver.RGICloseResourceCommands();
        assertEquals(1, gl.deletedFences);
        assertEquals(1, first.closed);
        assertEquals(1, second.closed);
    }

    @Test
    void sharedTrackerBudgetBackpressuresAnotherProviderWithoutExecutingItsList() {
        Owner first = owner();
        Owner second = owner();
        List<RGIGpuCompletion> tokens = new ArrayList<>();
        for (int i = 0; i < 256; i++) {
            tokens.add(record(first).tryExecuteTrackedResources(driver, playback));
        }
        RGICommandList next = record(second);
        int calls = playbackCalls;
        assertNull(next.tryExecuteTrackedResources(driver, playback));
        assertEquals(RGICommandList.State.SEALED, next.getState());
        assertEquals(calls, playbackCalls);
        assertEquals(0, second.retention.gpuUseCount());
        finish(tokens.get(0));
        RGIGpuCompletion secondToken = next.tryExecuteTrackedResources(driver, playback);
        assertNotNull(secondToken);
        for (int i = 1; i < tokens.size(); i++) {
            finish(tokens.get(i));
        }
        finish(secondToken);
        driver.RGICloseResourceCommands();
        assertEquals(257, gl.deletedFences);
    }

    @Test
    void ordinaryReplayCannotBypassSnapshotGpuOwnershipButRetiredHeldInputCanReplayTracked() {
        Owner owner = owner();
        RGICommandContext guarded = (RGICommandContext) Proxy.newProxyInstance(
                RGICommandContext.class.getClassLoader(), new Class<?>[]{RGICommandContext.class},
                (proxy, method, args) -> {
                    owner.retention.requireTrackedExecution(owner.input);
                    playbackCalls++;
                    return null;
                });
        RGICommandList plain = record(owner);
        assertThrows(IllegalStateException.class, () -> plain.execute(guarded));
        assertEquals(0, playbackCalls);
        assertTrue(gl.fences.isEmpty());
        RGICommandList tracked = record(owner);
        owner.retention.retireSnapshotVersion(owner.input);
        RGIGpuCompletion completion = tracked.tryExecuteTrackedResources(driver, guarded);
        assertEquals(2, playbackCalls);
        assertThrows(IllegalStateException.class, () -> owner.retention.requireTrackedExecution(owner.input));
        assertEquals(1, owner.retention.gpuUseCount());
        finish(completion);
        driver.RGICloseResourceCommands();
    }

    @Test
    void trackedAuthorizationRequiresCurrentScopeMembershipAndEndsAtSubmit() {
        Owner owner = owner();
        RGIVertexInput other = new RGIVertexInput() { };
        owner.retention.registerSnapshotVersion(other);
        RGIGpuResourceRetention first = owner.retention.openRecordingScope();
        RGIGpuResourceRetention second = owner.retention.openRecordingScope();
        first.retain(owner.input);
        second.retain(other);
        assertTrue(first.tryBeginGpuUse(driver));
        owner.retention.requireTrackedExecution(owner.input);
        assertThrows(IllegalStateException.class, () -> owner.retention.requireTrackedExecution(other));
        assertThrows(IllegalStateException.class, () -> second.tryBeginGpuUse(driver));
        assertEquals(1, owner.retention.gpuUseCount());
        RGIGpuCompletion firstToken = first.submitGpuUse();
        first.release(owner.input);
        assertThrows(IllegalStateException.class, () -> owner.retention.requireTrackedExecution(owner.input));
        assertTrue(second.tryBeginGpuUse(driver));
        owner.retention.requireTrackedExecution(other);
        assertThrows(IllegalStateException.class, () -> owner.retention.requireTrackedExecution(owner.input));
        RGIGpuCompletion secondToken = second.submitGpuUse();
        second.release(other);
        finish(firstToken);
        finish(secondToken);
        driver.RGICloseResourceCommands();
    }

    @Test
    void contextLossFreezesAllProvidersBeforeAnyAbandonCallbackAndCancelsPendingGpuUses() {
        Owner first = owner();
        Owner second = owner();
        RGIGpuCompletion pending = record(second).tryExecuteTrackedResources(driver, playback);
        RGICommandList held = record(first);
        Runnable checkFrozen = () -> {
            assertThrows(IllegalStateException.class,
                    () -> first.retention.registerSnapshotVersion(new RGIVertexInput() { }));
            assertThrows(IllegalStateException.class,
                    () -> second.retention.registerSnapshotVersion(new RGIVertexInput() { }));
        };
        first.onAbandon = checkFrozen;
        second.onAbandon = checkFrozen;
        assertThrows(IllegalStateException.class, driver::RGIResetGLObjects);
        assertEquals(RGIGpuCompletion.Status.FAILED, pending.getStatus());
        assertEquals(1, first.abandoned);
        assertEquals(1, second.abandoned);
        assertEquals(0, gl.deletedFences);
        assertTrue(first.destroyed.isEmpty());
        assertTrue(second.destroyed.isEmpty());
        assertThrows(IllegalStateException.class, () -> held.tryExecuteTrackedResources(driver, playback));
        assertThrows(IllegalStateException.class, () -> driver.createLegacyResourceRetention(
                new Owner(), Thread.currentThread(), 8));
        held.discard();
        driver.RGIResetGLObjects();
        assertEquals(1, first.abandoned);
        assertEquals(1, second.abandoned);
        Owner replacement = owner();
        assertThrows(IllegalStateException.class, () -> driver.RGIRetireGpuCompletion(pending));
        driver.RGICloseResourceCommands();
        assertEquals(List.of(replacement.input), replacement.destroyed);
        assertTrue(first.destroyed.isEmpty());
    }

    @Test
    void failedAbandonPreflightDoesNotFreezeAnyOwnerOrDeleteNativeObjects() {
        Owner first = owner();
        Owner second = owner();
        second.allowAbandon = false;
        assertThrows(IllegalStateException.class, driver::RGIResetGLObjects);
        first.retention.registerSnapshotVersion(new RGIVertexInput() { });
        second.retention.registerSnapshotVersion(new RGIVertexInput() { });
        assertEquals(0, first.abandoned);
        assertEquals(0, second.abandoned);
        second.allowAbandon = true;
        driver.RGICloseResourceCommands();
    }

    @Test
    void delayedResetDiscardsQueuedOldNamesBeforeNewContextAndReuploadsOriginalCpuData() {
        VertexBuffer vertices = new VertexBuffer(VertexBuffer.Type.Position);
        vertices.setupData(VertexBuffer.Usage.Static, 3, VertexBuffer.Format.Float,
                BufferUtils.createFloatBuffer(new float[]{1, 2, 3}));
        BufferObject uniform = new BufferObject();
        uniform.setData(BufferUtils.createByteBuffer(new byte[]{1, 2, 3, 4}));
        driver.RGIUpdateBufferData(vertices);
        driver.RGIUpdateUniformBufferObjectData(uniform);
        int oldVertexName = vertices.getId();
        int oldUniformName = uniform.getId();
        assertFalse(vertices.isUpdateNeeded());
        assertFalse(uniform.isUpdateNeeded());
        vertices.dispose();
        uniform.dispose();
        Owner owner = owner();
        RGICommandList held = record(owner);
        int uploads = gl.bufferUploads;
        assertThrows(IllegalStateException.class, driver::RGIResetGLObjects);
        assertEquals(-1, vertices.getId());
        assertEquals(-1, uniform.getId());
        assertTrue(vertices.isUpdateNeeded());
        assertTrue(uniform.isUpdateNeeded());
        // These names now belong to external allocations in the replacement context.
        gl.liveBuffers.clear();
        gl.liveBuffers.add(oldVertexName);
        gl.liveBuffers.add(oldUniformName);
        driver.RGIPostFrame();
        assertEquals(Set.of(oldVertexName, oldUniformName), gl.liveBuffers);
        assertTrue(gl.deletedBuffers.isEmpty());
        held.discard();
        driver.RGIResetGLObjects();
        driver.RGIPostFrame();
        assertEquals(Set.of(oldVertexName, oldUniformName), gl.liveBuffers);
        assertTrue(gl.deletedBuffers.isEmpty());
        driver.RGIUpdateBufferData(vertices);
        driver.RGIUpdateUniformBufferObjectData(uniform);
        assertEquals(uploads + 2, gl.bufferUploads);
        assertArrayEquals(new float[]{1, 2, 3}, gl.uploadedFloats);
        assertArrayEquals(new byte[]{1, 2, 3, 4}, gl.uploadedBytes);
        assertFalse(vertices.isUpdateNeeded());
        assertFalse(uniform.isUpdateNeeded());
        driver.RGIDeleteBuffer(vertices);
        driver.RGIDeleteBuffer(uniform);
        assertEquals(Set.of(oldVertexName, oldUniformName), gl.liveBuffers);
        driver.RGICloseResourceCommands();
    }

    @Test
    void failedAbandonCleanupStillFreezesAllOwnersAndRetriesOnlyIncompleteCleanup() {
        Owner first = owner();
        Owner second = owner();
        first.failAbandon = true;
        assertThrows(IllegalStateException.class, driver::RGIResetGLObjects);
        assertEquals(0, first.abandoned);
        assertEquals(1, second.abandoned);
        assertThrows(IllegalStateException.class,
                () -> first.retention.registerSnapshotVersion(new RGIVertexInput() { }));
        first.failAbandon = false;
        driver.RGIResetGLObjects();
        assertEquals(1, first.abandoned);
        assertEquals(1, second.abandoned);
        assertTrue(first.destroyed.isEmpty());
        assertTrue(second.destroyed.isEmpty());
        driver.RGICloseResourceCommands();
    }

    @Test
    void nativeRetirementCallbackCannotReenterAnyDriverLifecycleBeforeBroadcast() {
        Owner first = owner();
        Owner second = owner();
        RGIGpuCompletion token = record(first).tryExecuteTrackedResources(driver, playback);
        gl.waitResult = GL4.GL_ALREADY_SIGNALED;
        driver.RGIPollGpuCompletion(token);
        gl.onDelete = () -> {
            assertThrows(IllegalStateException.class, driver::RGIResetGLObjects);
            assertThrows(IllegalStateException.class, driver::RGICloseResourceCommands);
            assertThrows(IllegalStateException.class, () -> driver.closeLegacyResourceOwner(second));
            assertThrows(IllegalStateException.class,
                    () -> driver.createLegacyResourceRetention(new Owner(), Thread.currentThread(), 8));
            assertEquals(1, first.retention.gpuUseCount());
            assertEquals(0, first.abandoned);
            assertEquals(0, second.closed);
        };
        driver.RGIRetireGpuCompletion(token);
        gl.onDelete = null;
        assertEquals(0, first.retention.gpuUseCount());
        driver.RGICloseResourceCommands();
    }

    @Test
    void postFrameDestructorsCannotReenterLifecycleOfAnotherOwner() {
        Owner first = owner();
        Owner second = owner();
        first.onDestroy = () -> {
            assertThrows(IllegalStateException.class, driver::RGIResetGLObjects);
            assertThrows(IllegalStateException.class, driver::RGICloseResourceCommands);
            assertThrows(IllegalStateException.class, () -> driver.closeLegacyResourceOwner(second));
            assertEquals(0, second.closed);
        };
        first.retention.retireSnapshotVersion(first.input);
        driver.RGIPostFrame();
        assertEquals(List.of(first.input), first.destroyed);
        first.onDestroy = null;
        driver.RGICloseResourceCommands();
    }

    @Test
    void ownerBudgetAndDuplicateChecksAreBoundedAndSuccessfulCloseReturnsOneSlot() {
        List<Owner> owners = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            owners.add(owner());
        }
        assertThrows(IllegalStateException.class, this::owner);
        Owner first = owners.get(0);
        assertThrows(IllegalStateException.class,
                () -> driver.createLegacyResourceRetention(first, Thread.currentThread(), 8));
        driver.closeLegacyResourceOwner(first);
        Owner replacement = owner();
        driver.RGICloseResourceCommands();
        assertEquals(1, first.closed);
        assertEquals(1, replacement.closed);
    }

    private Owner owner() {
        Owner owner = new Owner();
        owner.retention = driver.createLegacyResourceRetention(owner, Thread.currentThread(), 16);
        owner.retention.registerSnapshotVersion(owner.input);
        return owner;
    }

    private RGICommandList record(Owner owner) {
        return record(owner.retention, owner.input);
    }

    private RGICommandList record(OpenGLResourceRetention retention, RGIVertexInput input) {
        RGICommandList list = new RGICommandList(retention);
        list.begin();
        list.RGISetVertexInput(input);
        list.RGIDrawPrimitive(0, 3, 1);
        list.seal();
        return list;
    }

    private void finish(RGIGpuCompletion completion) {
        gl.waitResult = GL4.GL_ALREADY_SIGNALED;
        driver.RGIPollGpuCompletion(completion);
        driver.RGIRetireGpuCompletion(completion);
    }

    private static final class Owner implements OpenGLContextResourceOwner {
        final RGIVertexInput input = new RGIVertexInput() { };
        final List<RGIResource> destroyed = new ArrayList<>();
        OpenGLResourceRetention retention;
        boolean stopped = true;
        boolean allowAbandon = true;
        boolean failClose;
        boolean failAbandon;
        int closed;
        int abandoned;
        Runnable onDestroy;
        Runnable onAbandon;

        @Override
        public void checkCanClose() {
            if (!stopped) {
                throw new IllegalStateException("Producer is still active");
            }
        }

        @Override
        public void destroyResource(RGIResource resource) {
            if (onDestroy != null) {
                onDestroy.run();
            }
            assertFalse(destroyed.contains(resource), "Native object was deleted twice");
            destroyed.add(resource);
        }

        @Override
        public void closeResources() {
            if (failClose) {
                throw new IllegalStateException("Failed owner allocation cleanup");
            }
            closed++;
        }

        @Override
        public void checkCanAbandon() {
            if (!allowAbandon) {
                throw new IllegalStateException("Owner is in native callback");
            }
        }

        @Override
        public void abandonResources() {
            if (onAbandon != null) {
                onAbandon.run();
            }
            if (failAbandon) {
                throw new IllegalStateException("Failed owner CPU allocation cleanup");
            }
            abandoned++;
        }
    }

    private static final class Recording implements InvocationHandler {
        final LegacyUniformCaptureTest.Recording legacy = new LegacyUniformCaptureTest.Recording();
        final Set<GLFence> fences = new HashSet<>();
        final Set<Integer> liveBuffers = new HashSet<>();
        final List<Integer> deletedBuffers = new ArrayList<>();
        int nextId = 50_000;
        int waitResult = GL4.GL_TIMEOUT_EXPIRED;
        int deletedFences;
        boolean failDelete;
        Runnable onDelete;
        int bufferUploads;
        float[] uploadedFloats;
        byte[] uploadedBytes;

        <T> T proxy(Class<T> type) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, this));
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            switch (method.getName()) {
                case "glGenBuffers":
                    int buffer = nextId++;
                    ((IntBuffer) args[0]).put(0, buffer);
                    liveBuffers.add(buffer);
                    return null;
                case "glDeleteBuffers":
                    IntBuffer deleted = ((IntBuffer) args[0]).duplicate();
                    while (deleted.hasRemaining()) {
                        int name = deleted.get();
                        assertTrue(liveBuffers.remove(name));
                        deletedBuffers.add(name);
                    }
                    return null;
                case "glBufferData":
                    if (args[1] instanceof Buffer) {
                        bufferUploads++;
                        if (args[1] instanceof FloatBuffer) {
                            FloatBuffer floats = ((FloatBuffer) args[1]).duplicate();
                            uploadedFloats = new float[floats.remaining()];
                            floats.get(uploadedFloats);
                        } else if (args[1] instanceof ByteBuffer) {
                            ByteBuffer bytes = ((ByteBuffer) args[1]).duplicate();
                            uploadedBytes = new byte[bytes.remaining()];
                            bytes.get(uploadedBytes);
                        }
                    }
                    return null;
                case "glFenceSync":
                    GLFence fence = new GLFence(nextId++, null);
                    fences.add(fence);
                    return fence;
                case "glClientWaitSync":
                    assertTrue(fences.contains(args[0]));
                    return waitResult;
                case "glDeleteSync":
                    if (onDelete != null) {
                        onDelete.run();
                    }
                    if (failDelete) {
                        throw new IllegalStateException("Native sync delete failed");
                    }
                    assertTrue(fences.remove(args[0]));
                    deletedFences++;
                    return null;
                default:
                    return legacy.invoke(proxy, method, args);
            }
        }
    }
}
