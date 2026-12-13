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

import com.jme3.renderer.rgi.RGIBuffer;
import com.jme3.renderer.rgi.RGICommands;
import com.jme3.renderer.rgi.RGIRecordedResourceRetention;
import com.jme3.renderer.rgi.RGIResource;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises OpenGL's ordered-write permission without creating a native context. */
class OpenGLRecordedUploadRetentionTest {
    private static final class Buffer implements RGIBuffer {
    }

    private static final class Resource implements RGIResource {
    }

    private static final class Target implements RGICommands {
        OpenGLResourceRetention retention;
        final List<String> uploads = new ArrayList<>();
        boolean failUpload;
        Runnable beforeUpload = () -> { };

        @Override
        public void RGIUpdateBufferResource(RGIBuffer buffer, long offset, ByteBuffer snapshot) {
            retention.update(buffer, () -> {
                beforeUpload.run();
                if (failUpload) {
                    throw new IllegalStateException("Injected native upload failure");
                }
                ByteBuffer source = snapshot.duplicate();
                long destination = offset;
                while (source.hasRemaining()) {
                    uploads.add(destination++ + ":" + source.get());
                }
            });
        }
    }

    private static final class Fixture {
        final Buffer buffer = new Buffer();
        final Resource input = new Resource();
        final Resource bindings = new Resource();
        final Target target = new Target();
        final List<RGIResource> destroyed = new ArrayList<>();
        final OpenGLResourceRetention retention = new OpenGLResourceRetention(
                Thread.currentThread(), destroyed::add, target);

        Fixture() {
            target.retention = retention;
            retention.register(buffer);
            retention.register(input, buffer);
            retention.register(bindings, input);
        }

        RGIRecordedResourceRetention scope() {
            return retention.openRecordingScope();
        }
    }

    @Test
    void repeatedScopeUsesRemainExclusiveOnlyAfterOtherOwnersRelease() {
        Fixture fixture = new Fixture();
        RGIRecordedResourceRetention writer = fixture.scope();
        RGIRecordedResourceRetention reader = fixture.scope();
        for (int i = 0; i < 512; i++) {
            writer.retain(fixture.input);
            writer.retain(fixture.buffer);
        }
        reader.retain(fixture.bindings);
        fixture.retention.retain(fixture.buffer);
        assertThrows(IllegalStateException.class,
                () -> writer.updateBuffer(fixture.target, fixture.buffer, 0, bytes(1)));
        reader.release(fixture.bindings);
        assertThrows(IllegalStateException.class,
                () -> writer.updateBuffer(fixture.target, fixture.buffer, 0, bytes(1)));
        fixture.retention.release(fixture.buffer);
        writer.updateBuffer(fixture.target, fixture.buffer, 0, bytes(2));
        for (int i = 0; i < 511; i++) {
            writer.release(fixture.input);
            writer.release(fixture.buffer);
        }
        writer.release(fixture.input);
        fixture.retention.requestDestroy(fixture.input);
        fixture.retention.requestDestroy(fixture.buffer);
        fixture.retention.drain();
        assertEquals(List.of(fixture.input), fixture.destroyed);
        writer.updateBuffer(fixture.target, fixture.buffer, 1, bytes(3));
        assertEquals(List.of("0:2", "1:3"), fixture.target.uploads);
        writer.release(fixture.buffer);
        fixture.retention.drain();
        assertEquals(List.of(fixture.input, fixture.buffer), fixture.destroyed);
    }

    @Test
    void repeatedScopeRetainStillRejectsRetiredDependenciesWithoutLeakingCounts() {
        Fixture fixture = new Fixture();
        RGIRecordedResourceRetention scope = fixture.scope();
        scope.retain(fixture.input);
        fixture.retention.requestDestroy(fixture.buffer);
        assertThrows(IllegalArgumentException.class, () -> scope.retain(fixture.input));
        assertThrows(IllegalArgumentException.class, () -> scope.retain(fixture.bindings));
        scope.release(fixture.input);
        fixture.retention.drain();
        assertEquals(List.of(fixture.buffer), fixture.destroyed);
        fixture.retention.requestClose();
        fixture.retention.drain();
        assertEquals(3, fixture.destroyed.size());
    }

    @Test
    void anotherScopesTransitiveHoldBlocksTheUploadUntilReleased() {
        Fixture fixture = new Fixture();
        RGIRecordedResourceRetention writer = fixture.scope();
        RGIRecordedResourceRetention reader = writer.openRecordingScope();
        assertNotSame(writer, reader);
        writer.retain(fixture.buffer);
        reader.retain(fixture.bindings);
        assertThrows(IllegalStateException.class,
                () -> writer.updateBuffer(fixture.target, fixture.buffer, 0, bytes(4)));
        assertTrue(fixture.target.uploads.isEmpty());
        reader.release(fixture.bindings);
        writer.updateBuffer(fixture.target, fixture.buffer, 0, bytes(4));
        assertEquals(List.of("0:4"), fixture.target.uploads);
        writer.release(fixture.buffer);
        fixture.retention.requestClose();
        fixture.retention.drain();
        assertEquals(3, fixture.destroyed.size());
    }

    @Test
    void exclusiveScopeUploadsInOrderWithoutTemporarilyDroppingHolds() {
        Fixture fixture = new Fixture();
        RGIRecordedResourceRetention scope = fixture.scope();
        scope.retain(fixture.bindings);
        scope.retain(fixture.input);
        scope.retain(fixture.buffer);
        fixture.target.beforeUpload = () -> assertThrows(IllegalStateException.class, fixture.retention::requestClose);
        ByteBuffer first = bytes(99, 1, 2, 99);
        first.position(1);
        first.limit(3);
        scope.updateBuffer(fixture.target, fixture.buffer, 2, first);
        scope.updateBuffer(fixture.target, fixture.buffer, 4, bytes(3));
        assertEquals(List.of("2:1", "3:2", "4:3"), fixture.target.uploads);
        assertEquals(1, first.position());
        assertEquals(3, first.limit());
        scope.release(fixture.bindings);
        scope.release(fixture.input);
        scope.release(fixture.buffer);
        fixture.retention.requestClose();
        fixture.retention.drain();
        assertEquals(3, fixture.destroyed.size());
    }

    @Test
    void pendingDestroyAllowsPreviouslyRetainedUploadButRejectsNewRetains() {
        Fixture fixture = new Fixture();
        RGIRecordedResourceRetention oldScope = fixture.scope();
        oldScope.retain(fixture.input);
        fixture.retention.requestDestroy(fixture.buffer);
        fixture.retention.drain();
        assertTrue(fixture.destroyed.isEmpty());
        assertThrows(IllegalArgumentException.class, () -> fixture.scope().retain(fixture.buffer));
        assertThrows(IllegalArgumentException.class, () -> fixture.scope().retain(fixture.bindings));
        assertThrows(IllegalArgumentException.class, () -> oldScope.retain(fixture.buffer));
        oldScope.updateBuffer(fixture.target, fixture.buffer, 7, bytes(8));
        assertEquals(List.of("7:8"), fixture.target.uploads);
        oldScope.release(fixture.input);
        fixture.retention.drain();
        assertEquals(List.of(fixture.buffer), fixture.destroyed);
        assertThrows(IllegalArgumentException.class,
                () -> oldScope.updateBuffer(fixture.target, fixture.buffer, 0, bytes(1)));
    }

    @Test
    void foreignTargetsAndNonOwnerUploadThreadsAreRejected() throws Exception {
        Fixture fixture = new Fixture();
        RGIRecordedResourceRetention scope = fixture.scope();
        scope.retain(fixture.buffer);
        RGICommands foreign = new RGICommands() { };
        assertThrows(IllegalArgumentException.class,
                () -> scope.updateBuffer(foreign, fixture.buffer, 0, bytes(1)));
        assertThrows(IllegalArgumentException.class,
                () -> scope.updateBuffer(null, fixture.buffer, 0, bytes(1)));
        FutureTask<Void> upload = new FutureTask<>(() -> {
            assertThrows(IllegalStateException.class,
                    () -> scope.updateBuffer(fixture.target, fixture.buffer, 0, bytes(1)));
            return null;
        });
        Thread worker = new Thread(upload, "Invalid upload owner");
        worker.start();
        upload.get(5, TimeUnit.SECONDS);
        worker.join();
        assertTrue(fixture.target.uploads.isEmpty());
        scope.updateBuffer(fixture.target, fixture.buffer, 0, bytes(2));
        scope.release(fixture.buffer);
    }

    @Test
    void nativeUploadFailureClearsOrderedWritePermission() {
        Fixture fixture = new Fixture();
        RGIRecordedResourceRetention scope = fixture.scope();
        scope.retain(fixture.buffer);
        fixture.target.failUpload = true;
        assertThrows(IllegalStateException.class,
                () -> scope.updateBuffer(fixture.target, fixture.buffer, 0, bytes(1)));
        fixture.target.failUpload = false;
        assertThrows(IllegalStateException.class,
                () -> fixture.target.RGIUpdateBufferResource(fixture.buffer, 0, bytes(2)));
        assertTrue(fixture.target.uploads.isEmpty());
        scope.updateBuffer(fixture.target, fixture.buffer, 0, bytes(3));
        assertEquals(List.of("0:3"), fixture.target.uploads);
        scope.release(fixture.buffer);
        fixture.target.RGIUpdateBufferResource(fixture.buffer, 1, bytes(4));
        assertEquals(List.of("0:3", "1:4"), fixture.target.uploads);
    }

    @Test
    void scopesCannotReleaseAnotherScopesDirectOrTheirOwnTransitiveHold() {
        Fixture fixture = new Fixture();
        RGIRecordedResourceRetention first = fixture.scope();
        RGIRecordedResourceRetention second = fixture.scope();
        first.retain(fixture.input);
        second.retain(fixture.buffer);
        assertThrows(IllegalStateException.class, () -> first.release(fixture.buffer));
        assertThrows(IllegalStateException.class, () -> second.release(fixture.input));
        assertThrows(IllegalStateException.class, fixture.retention::requestClose);
        assertThrows(IllegalStateException.class,
                () -> second.updateBuffer(fixture.target, fixture.buffer, 0, bytes(1)));
        first.release(fixture.input);
        second.updateBuffer(fixture.target, fixture.buffer, 0, bytes(2));
        second.release(fixture.buffer);
        assertThrows(IllegalStateException.class, () -> second.release(fixture.buffer));
        fixture.retention.requestClose();
        fixture.retention.drain();
        assertEquals(3, fixture.destroyed.size());
    }

    @Test
    void unscopedHoldsAlsoBlockAndGlobalProviderCannotUpload() {
        Fixture fixture = new Fixture();
        RGIRecordedResourceRetention scope = fixture.scope();
        assertThrows(IllegalStateException.class,
                () -> scope.updateBuffer(fixture.target, fixture.buffer, 0, bytes(1)));
        scope.retain(fixture.buffer);
        fixture.retention.retain(fixture.input);
        assertThrows(IllegalStateException.class,
                () -> scope.updateBuffer(fixture.target, fixture.buffer, 0, bytes(1)));
        assertThrows(IllegalStateException.class,
                () -> fixture.retention.updateBuffer(fixture.target, fixture.buffer, 0, bytes(1)));
        fixture.retention.release(fixture.input);
        scope.updateBuffer(fixture.target, fixture.buffer, 0, bytes(2));
        scope.release(fixture.buffer);
        assertEquals(List.of("0:2"), fixture.target.uploads);
    }

    @Test
    void globalReleaseCannotConsumeScopedReferencesOrChangeTheirCounts() {
        Fixture fixture = new Fixture();
        RGIRecordedResourceRetention scope = fixture.scope();
        scope.retain(fixture.buffer);
        scope.retain(fixture.input);
        assertThrows(IllegalStateException.class, () -> fixture.retention.release(fixture.buffer));
        assertThrows(IllegalStateException.class, () -> fixture.retention.release(fixture.input));
        fixture.retention.retain(fixture.buffer);
        assertThrows(IllegalStateException.class,
                () -> scope.updateBuffer(fixture.target, fixture.buffer, 0, bytes(1)));
        fixture.retention.release(fixture.buffer);
        assertThrows(IllegalStateException.class, () -> fixture.retention.release(fixture.buffer));
        scope.updateBuffer(fixture.target, fixture.buffer, 0, bytes(2));
        assertEquals(List.of("0:2"), fixture.target.uploads);
        scope.release(fixture.input);
        scope.release(fixture.buffer);
        fixture.retention.requestClose();
        fixture.retention.drain();
        assertEquals(3, fixture.destroyed.size());
    }

    @Test
    void nativeCallbackCannotReenterRetentionOfTheVersionBeingUploaded() {
        Fixture fixture = new Fixture();
        RGIRecordedResourceRetention writer = fixture.scope();
        RGIRecordedResourceRetention reader = fixture.scope();
        writer.retain(fixture.buffer);
        fixture.target.beforeUpload = () -> {
            assertThrows(IllegalStateException.class, () -> fixture.retention.retain(fixture.buffer));
            assertThrows(IllegalStateException.class, () -> writer.retain(fixture.buffer));
            assertThrows(IllegalStateException.class, () -> fixture.retention.retain(fixture.bindings));
            assertThrows(IllegalStateException.class, () -> reader.retain(fixture.bindings));
            assertThrows(IllegalStateException.class,
                    () -> writer.updateBuffer(fixture.target, fixture.buffer, 0, bytes(9)));
            assertThrows(IllegalStateException.class, () -> reader.release(fixture.bindings));
        };
        writer.updateBuffer(fixture.target, fixture.buffer, 0, bytes(1));
        assertEquals(List.of("0:1"), fixture.target.uploads);
        fixture.target.beforeUpload = () -> { };
        reader.retain(fixture.bindings);
        assertThrows(IllegalStateException.class,
                () -> writer.updateBuffer(fixture.target, fixture.buffer, 1, bytes(2)));
        reader.release(fixture.bindings);
        writer.updateBuffer(fixture.target, fixture.buffer, 1, bytes(3));
        assertEquals(List.of("0:1", "1:3"), fixture.target.uploads);
        writer.release(fixture.buffer);
        fixture.retention.requestClose();
        fixture.retention.drain();
        assertEquals(3, fixture.destroyed.size());
    }

    private static ByteBuffer bytes(int... values) {
        ByteBuffer result = ByteBuffer.allocateDirect(values.length);
        for (int value : values) {
            result.put((byte) value);
        }
        return result.flip();
    }
}
