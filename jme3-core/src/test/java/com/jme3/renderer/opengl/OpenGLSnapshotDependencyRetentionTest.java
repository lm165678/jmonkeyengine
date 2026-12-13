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

import com.jme3.renderer.rgi.RGIGpuResourceRetention;
import com.jme3.renderer.rgi.RGIResource;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OpenGLSnapshotDependencyRetentionTest {
    private static final class Resource implements RGIResource {
    }

    @Test
    void sharedStorageSurvivesAllParentDestructorsRegardlessOfRetirementOrder() {
        List<RGIResource> destroyed = new ArrayList<>();
        OpenGLResourceRetention versions = versions(destroyed::add, 4);
        Resource storage = new Resource();
        Resource firstLayout = new Resource();
        Resource secondLayout = new Resource();
        Resource target = new Resource();
        versions.registerSnapshotVersion(storage);
        versions.registerSnapshotVersion(firstLayout, storage, storage);
        versions.registerSnapshotVersion(secondLayout, storage);
        versions.registerSnapshotVersion(target, firstLayout);
        versions.retireSnapshotVersion(storage);
        versions.retireSnapshotVersion(firstLayout);
        versions.retireSnapshotVersion(secondLayout);
        versions.retireSnapshotVersion(target);
        versions.drain();
        assertEquals(4, destroyed.size());
        assertTrue(destroyed.indexOf(target) < destroyed.indexOf(firstLayout));
        assertTrue(destroyed.indexOf(firstLayout) < destroyed.indexOf(storage));
        assertTrue(destroyed.indexOf(secondLayout) < destroyed.indexOf(storage));
        versions.registerSnapshotVersion(new Resource());
        versions.requestClose();
        versions.drain();
    }

    @Test
    void failedParentDestructionKeepsStorageAndVersionBudgetUntilRetrySucceeds() {
        Resource storage = new Resource();
        Resource layout = new Resource();
        List<RGIResource> destroyed = new ArrayList<>();
        int[] attempts = {0};
        OpenGLResourceRetention versions = versions(resource -> {
            if (resource == layout && attempts[0]++ == 0) {
                throw new IllegalStateException("Framebuffer deletion failed");
            }
            destroyed.add(resource);
        }, 2);
        versions.registerSnapshotVersion(storage);
        versions.registerSnapshotVersion(layout, storage);
        versions.retireSnapshotVersion(storage);
        versions.retireSnapshotVersion(layout);
        assertThrows(IllegalStateException.class, versions::drain);
        assertTrue(versions.contains(storage));
        assertTrue(versions.contains(layout));
        assertTrue(destroyed.isEmpty());
        assertThrows(IllegalStateException.class, () -> versions.registerSnapshotVersion(new Resource()));
        versions.drain();
        assertEquals(List.of(layout, storage), destroyed);
        assertEquals(2, attempts[0]);
        versions.drain();
        assertEquals(2, destroyed.size());
    }

    @Test
    void existingParentCanStillUseRetiredDependencyButCannotResurrectItDirectly() {
        List<RGIResource> destroyed = new ArrayList<>();
        OpenGLResourceRetention versions = versions(destroyed::add, 4);
        Resource storage = new Resource();
        Resource layout = new Resource();
        Resource target = new Resource();
        versions.registerSnapshotVersion(storage);
        versions.registerSnapshotVersion(layout, storage);
        versions.retireSnapshotVersion(storage);
        versions.drain();
        assertTrue(destroyed.isEmpty());
        assertThrows(IllegalArgumentException.class, () -> versions.retain(storage));
        assertThrows(IllegalArgumentException.class,
                () -> versions.registerSnapshotVersion(new Resource(), storage));
        versions.registerSnapshotVersion(target, layout);
        versions.retain(target);
        versions.retireSnapshotVersion(layout);
        versions.retireSnapshotVersion(target);
        versions.drain();
        assertTrue(destroyed.isEmpty());
        versions.release(target);
        versions.drain();
        assertEquals(List.of(target, layout, storage), destroyed);
    }

    @Test
    void failedRegistrationDoesNotTakeDependencyOwnershipOrConsumeBudget() {
        List<RGIResource> destroyed = new ArrayList<>();
        OpenGLResourceRetention versions = versions(destroyed::add, 2);
        Resource storage = new Resource();
        Resource layout = new Resource();
        versions.registerSnapshotVersion(storage);
        assertThrows(IllegalArgumentException.class,
                () -> versions.registerSnapshotVersion(layout, storage, new Resource()));
        versions.registerSnapshotVersion(layout, storage);
        assertThrows(IllegalStateException.class,
                () -> versions.registerSnapshotVersion(new Resource(), layout));
        versions.requestClose();
        versions.drain();
        assertEquals(List.of(layout, storage), destroyed);
    }

    @Test
    void closingGateRejectsEmptyScopeAndMetadataForeverButStillAllowsCleanupRetry() {
        int[] attempts = {0};
        OpenGLResourceRetention versions = versions(resource -> {
            if (attempts[0]++ == 0) {
                throw new IllegalStateException("Delete failed");
            }
        }, 2);
        Resource resource = new Resource();
        versions.registerSnapshotVersion(resource);
        RGIGpuResourceRetention emptyScope = versions.openRecordingScope();
        versions.requestClose();
        assertThrows(IllegalStateException.class, () -> versions.registerSnapshotVersion(new Resource()));
        assertThrows(IllegalStateException.class, () -> versions.retain(resource));
        assertThrows(IllegalStateException.class, () -> versions.update(resource, () -> fail("Closed update")));
        assertThrows(IllegalStateException.class, () -> emptyScope.tryBeginGpuUse(null));
        assertThrows(IllegalStateException.class, versions::drain);
        versions.checkCanCloseGpuUses();
        versions.requestClose();
        versions.drain();
        versions.invalidate();
        assertThrows(IllegalStateException.class, () -> versions.registerSnapshotVersion(new Resource()));
        assertEquals(2, attempts[0]);
    }

    @Test
    void closingAnAlreadyEmptyRegistryStillSealsAllFutureUses() {
        OpenGLResourceRetention versions = versions(resource -> fail("No resources"), 2);
        RGIGpuResourceRetention scope = versions.openRecordingScope();
        versions.requestClose();
        assertThrows(IllegalStateException.class, () -> versions.registerSnapshotVersion(new Resource()));
        assertThrows(IllegalStateException.class, () -> scope.tryBeginGpuUse(null));
        versions.requestClose();
        versions.drain();
    }

    @Test
    void failedClosePreflightDoesNotSealProducerMetadata() {
        List<RGIResource> destroyed = new ArrayList<>();
        OpenGLResourceRetention versions = versions(destroyed::add, 2);
        Resource first = new Resource();
        Resource second = new Resource();
        versions.registerSnapshotVersion(first);
        versions.retain(first);
        assertThrows(IllegalStateException.class, versions::requestClose);
        versions.registerSnapshotVersion(second);
        versions.retain(second);
        versions.release(second);
        versions.release(first);
        versions.requestClose();
        versions.drain();
        assertEquals(2, destroyed.size());
    }

    @Test
    void contextLossDropsOwnershipGraphWithoutCallingAnyDestructor() {
        OpenGLResourceRetention versions = versions(resource -> fail("Old GL deletion"), 2);
        Resource storage = new Resource();
        Resource layout = new Resource();
        versions.registerSnapshotVersion(storage);
        versions.registerSnapshotVersion(layout, storage);
        versions.retain(layout);
        versions.abandonGpuGeneration(new IllegalStateException("Context lost"));
        assertThrows(IllegalStateException.class, versions::invalidate);
        assertThrows(IllegalStateException.class, () -> versions.retain(layout));
        versions.release(layout);
        versions.invalidate();
        versions.drain();
        assertFalse(versions.contains(storage));
        assertThrows(IllegalStateException.class, () -> versions.registerSnapshotVersion(new Resource()));
    }

    @Test
    void wholeScopeReleaseCollapsesRepeatedRootsWithoutReleasingAnotherScope() {
        List<RGIResource> destroyed = new ArrayList<>();
        OpenGLResourceRetention versions = versions(destroyed::add, 4);
        Resource storage = new Resource();
        Resource first = new Resource();
        Resource second = new Resource();
        versions.registerSnapshotVersion(storage);
        versions.registerSnapshotVersion(first, storage);
        versions.registerSnapshotVersion(second, storage);
        RGIGpuResourceRetention a = versions.openRecordingScope();
        RGIGpuResourceRetention b = versions.openRecordingScope();
        for (int i = 0; i < 100; i++) {
            a.retain(first);
            a.retain(second);
            a.retain(storage);
        }
        b.retain(first);
        assertFalse(versions.tryReleaseRecordingScope(), "Global ownership is not a private batch");
        assertTrue(a.tryReleaseRecordingScope());
        assertTrue(a.tryReleaseRecordingScope(), "An empty scope can be released again");
        // Reuse a while b still owns the same dependency; cached lookup identities
        // must not revive recycled counters from a's previous batch.
        a.retain(second);
        versions.retireSnapshotVersion(first);
        versions.retireSnapshotVersion(second);
        versions.retireSnapshotVersion(storage);
        versions.drain();
        assertTrue(destroyed.isEmpty());
        assertTrue(a.tryReleaseRecordingScope());
        versions.drain();
        assertEquals(List.of(second), destroyed);
        b.release(first);
        versions.drain();
        assertEquals(List.of(second, first, storage), destroyed);
        assertThrows(IllegalArgumentException.class, () -> a.retain(first));
    }

    private OpenGLResourceRetention versions(java.util.function.Consumer<RGIResource> destroy, int budget) {
        return new OpenGLResourceRetention(Thread.currentThread(), destroy, null,
                Thread.currentThread(), budget);
    }
}
