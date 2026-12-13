/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 *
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
package com.jme3.renderer.rgi;

import com.jme3.material.RenderState;
import com.jme3.scene.Mesh;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.Shader;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RGIRendererRecordingRouteTest {
    @Test
    void changingDeviceRequiresCleanupAndInvalidatesOldRoutes() {
        RecordingRouteTestBackend first = new RecordingRouteTestBackend();
        RecordingRouteTestBackend next = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(first.backend);
        renderer.initialize();
        try (RGIRenderer.RecordingRoute old = renderer.createRecordingRoute(new RecordingRouteTestBackend().backend)) {
            assertThrows(IllegalStateException.class, () -> renderer.initializeReplacement(next.backend));
            renderer.cleanup();
            assertThrows(IllegalStateException.class, () -> renderer.initializeReplacement(first.backend));
            renderer.initializeReplacement(next.backend);
            assertSame(next.backend, renderer.getRGI());
            assertThrows(IllegalStateException.class, old::open);
            first.clear();
            next.clear();
            renderer.clearBuffers(true, true, false);
            assertTrue(first.calls.isEmpty());
            assertEquals(Arrays.asList("RGIClearBuffers"), next.calls);
        } finally {
            renderer.cleanup();
        }
    }

    @Test
    void sameFacadeRoutesCommonAndLowLevelCallsThenRestoresAfterFailure() {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RecordingRouteTestBackend recorded = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        RGIRenderer retainedByProcessor = renderer;
        try (RGIRenderer.RecordingRoute route = renderer.createRecordingRoute(recorded.backend)) {
            direct.clear();
            recorded.clear();
            RuntimeException expected = new RuntimeException("pass failure");
            assertSame(expected, assertThrows(RuntimeException.class, () -> {
                try (RGIRenderer.RecordingScope ignored = route.open()) {
                    assertSame(recorded.backend, retainedByProcessor.getRGI());
                    retainedByProcessor.setViewPort(1, 2, 30, 40);
                    retainedByProcessor.clearBuffers(true, true, false);
                    retainedByProcessor.resourceBarrier(1);
                    ((RGILegacyBackend) retainedByProcessor.getRGI()).RGIClearClipRect();
                    throw expected;
                }
            }));
            assertSame(direct.backend, renderer.getRGI());
            assertTrue(direct.calls.isEmpty(), "Recording must not leak into the original driver");
            assertEquals(Arrays.asList("RGISetViewPort", "RGIClearBuffers",
                    "RGIResourceBarrier", "RGIClearClipRect"), recorded.calls);
            renderer.clearBuffers(false, false, true);
            assertEquals(Arrays.asList("RGIClearBuffers"), direct.calls);
        }
    }

    @Test
    void everyRouteRetainsItsOwnPreparedShaderAndState() {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RecordingRouteTestBackend first = new RecordingRouteTestBackend();
        RecordingRouteTestBackend second = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        Mesh mesh = new Quad(1, 1);
        Shader directShader = new Shader();
        Shader firstShader = new Shader();
        Shader secondShader = new Shader();
        RenderState directState = new RenderState();
        RenderState firstState = new RenderState();
        RenderState secondState = new RenderState();
        renderer.prepareShader(directShader);
        renderer.prepareRenderState(directState);
        try (RGIRenderer.RecordingRoute a = renderer.createRecordingRoute(first.backend);
                RGIRenderer.RecordingRoute b = renderer.createRecordingRoute(second.backend)) {
            try (RGIRenderer.RecordingScope ignored = a.open()) {
                renderer.prepareShader(firstShader);
                renderer.prepareRenderState(firstState);
                renderer.renderMesh(mesh, 0, 1, null);
            }
            try (RGIRenderer.RecordingScope ignored = b.open()) {
                renderer.prepareShader(secondShader);
                renderer.prepareRenderState(secondState);
                renderer.renderMesh(mesh, 0, 1, null);
            }
            renderer.renderMesh(mesh, 0, 1, null);
            assertSame(directShader, direct.consumedShader);
            assertSame(directState, direct.consumedState);
            try (RGIRenderer.RecordingScope ignored = a.open()) {
                renderer.renderMesh(mesh, 0, 1, null);
                assertSame(firstShader, first.consumedShader);
                assertSame(firstState, first.consumedState);
                renderer.invalidateState();
            }
            try (RGIRenderer.RecordingScope ignored = b.open()) {
                renderer.renderMesh(mesh, 0, 1, null);
                assertSame(secondShader, second.consumedShader);
                assertSame(secondState, second.consumedState);
            }
            renderer.renderMesh(mesh, 0, 1, null);
            assertSame(directShader, direct.consumedShader);
            assertSame(directState, direct.consumedState);
        }
    }

    @Test
    void sameBackendCanHaveSeparatelyOwnedSubmissionRoutes() {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        Shader first = new Shader();
        Shader second = new Shader();
        try (RGIRenderer.RecordingRoute a = renderer.createRecordingRoute(target.backend);
                RGIRenderer.RecordingRoute b = renderer.createRecordingRoute(target.backend)) {
            try (RGIRenderer.RecordingScope ignored = a.open()) {
                renderer.prepareShader(first);
            }
            try (RGIRenderer.RecordingScope ignored = b.open()) {
                renderer.prepareShader(second);
            }
            try (RGIRenderer.RecordingScope ignored = a.open()) {
                renderer.renderMesh(new Quad(1, 1), 0, 1, null);
                assertSame(first, target.consumedShader);
            }
        }
    }

    @Test
    void nestingLifecycleAndRouteDestructionAreRejectedWhileActive() {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        try (RGIRenderer.RecordingRoute route = renderer.createRecordingRoute(target.backend);
                RGIRenderer.RecordingRoute other = renderer.createRecordingRoute(target.backend)) {
            direct.clear();
            target.clear();
            try (RGIRenderer.RecordingScope ignored = route.open()) {
                assertThrows(IllegalStateException.class, route::open);
                assertThrows(IllegalStateException.class, other::open);
                assertThrows(IllegalStateException.class, route::close);
                assertThrows(IllegalStateException.class, other::close);
                assertThrows(IllegalStateException.class, () -> renderer.createRecordingRoute(direct.backend));
                assertThrows(IllegalStateException.class, renderer::initialize);
                assertThrows(IllegalStateException.class, renderer::resetGLObjects);
                assertThrows(IllegalStateException.class, renderer::cleanup);
                assertSame(target.backend, renderer.getRGI());
                assertTrue(direct.calls.isEmpty());
                assertTrue(target.calls.isEmpty());
            }
            assertSame(direct.backend, renderer.getRGI());
        }
    }

    @Test
    void closedScopeCannotCloseANewerScopeAndClosedRouteCannotReopen() {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        RGIRenderer.RecordingRoute route = renderer.createRecordingRoute(target.backend);
        RGIRenderer.RecordingScope old = route.open();
        old.close();
        try (RGIRenderer.RecordingScope current = route.open()) {
            old.close();
            assertSame(target.backend, renderer.getRGI());
        }
        route.close();
        route.close();
        assertThrows(IllegalStateException.class, route::open);
        assertSame(direct.backend, renderer.getRGI());
    }

    @Test
    void wrongThreadCannotCreateOpenOrCloseRoutesOrScopes() throws Exception {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        try (RGIRenderer.RecordingRoute route = renderer.createRecordingRoute(target.backend)) {
            offThread(() -> {
                assertThrows(IllegalStateException.class, () -> renderer.createRecordingRoute(target.backend));
                assertThrows(IllegalStateException.class, route::open);
                assertThrows(IllegalStateException.class, route::close);
            });
            try (RGIRenderer.RecordingScope scope = route.open()) {
                offThread(() -> assertThrows(IllegalStateException.class, scope::close));
                assertSame(target.backend, renderer.getRGI());
            }
            assertSame(direct.backend, renderer.getRGI());
        }
    }

    @Test
    void failedOrReentrantRouteConstructionLeavesOriginalBackendUsable() {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        try (RGIRenderer.RecordingRoute existing = renderer.createRecordingRoute(target.backend)) {
            target.commandContextHook = () -> {
                assertThrows(IllegalStateException.class, existing::open);
                assertThrows(IllegalStateException.class, existing::close);
                assertThrows(IllegalStateException.class, () -> renderer.createRecordingRoute(target.backend));
                assertThrows(IllegalStateException.class, renderer::cleanup);
                throw target.failure;
            };
            assertSame(target.failure, assertThrows(IllegalStateException.class,
                    () -> renderer.createRecordingRoute(target.backend)));
            assertSame(direct.backend, renderer.getRGI());
            target.commandContextHook = null;
            target.nullCommandContext = true;
            assertThrows(NullPointerException.class, () -> renderer.createRecordingRoute(target.backend));
            target.nullCommandContext = false;
            try (RGIRenderer.RecordingScope ignored = existing.open()) {
                renderer.clearBuffers(true, false, false);
            }
        }
        try (RGIRenderer.RecordingRoute recovered = renderer.createRecordingRoute(target.backend);
                RGIRenderer.RecordingScope ignored = recovered.open()) {
            assertSame(target.backend, renderer.getRGI());
        }
    }

    @Test
    void invalidBackendCannotBecomeActive() {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        assertThrows(IllegalArgumentException.class, () -> renderer.createRecordingRoute(direct.backend));
        assertThrows(IllegalArgumentException.class, () -> renderer.createRecordingRoute(null));
        RGIInterface noBridge = (RGIInterface) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{RGILegacyBackend.class}, (proxy, method, args) -> null);
        assertThrows(IllegalArgumentException.class, () -> renderer.createRecordingRoute(noBridge));
        assertSame(direct.backend, renderer.getRGI());
    }

    @Test
    void backendFailurePropagatesWithoutFallbackAndScopeStillRestores() {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        try (RGIRenderer.RecordingRoute route = renderer.createRecordingRoute(target.backend)) {
            direct.clear();
            target.failingMethod = "RGIClearBuffers";
            assertSame(target.failure, assertThrows(IllegalStateException.class, () -> {
                try (RGIRenderer.RecordingScope ignored = route.open()) {
                    renderer.clearBuffers(true, true, false);
                }
            }));
            assertSame(direct.backend, renderer.getRGI());
            assertTrue(direct.calls.isEmpty());
        }
    }

    @Test
    void deviceLifecycleInvalidatesOldRoutesAndCleanupRequiresInitialization() {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        try (RGIRenderer.RecordingRoute beforeReset = renderer.createRecordingRoute(target.backend)) {
            renderer.resetGLObjects();
            assertThrows(IllegalStateException.class, beforeReset::open);
        }
        try (RGIRenderer.RecordingRoute beforeInit = renderer.createRecordingRoute(target.backend)) {
            renderer.initialize();
            assertThrows(IllegalStateException.class, beforeInit::open);
        }
        try (RGIRenderer.RecordingRoute beforeClose = renderer.createRecordingRoute(target.backend)) {
            renderer.cleanup();
            assertThrows(IllegalStateException.class, beforeClose::open);
            assertThrows(IllegalStateException.class, () -> renderer.createRecordingRoute(target.backend));
        }
        renderer.initialize();
        try (RGIRenderer.RecordingRoute restored = renderer.createRecordingRoute(target.backend);
                RGIRenderer.RecordingScope ignored = restored.open()) {
            assertSame(target.backend, renderer.getRGI());
        }
    }

    @Test
    void failedLifecycleDoesNotReviveAnOldRoute() {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        try (RGIRenderer.RecordingRoute route = renderer.createRecordingRoute(target.backend)) {
            direct.failingMethod = "RGIResetGLObjects";
            assertThrows(IllegalStateException.class, renderer::resetGLObjects);
            assertThrows(IllegalStateException.class, route::open);
            assertSame(direct.backend, renderer.getRGI());
        }
    }

    @Test
    void suspensionRestoresDirectSubmissionAndResumesSameRecordedBindings() {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        Shader directShader = new Shader();
        Shader nextDirectShader = new Shader();
        Shader recordedShader = new Shader();
        RenderState directState = new RenderState();
        RenderState recordedState = new RenderState();
        Mesh mesh = new Quad(1, 1);
        renderer.prepareShader(directShader);
        renderer.prepareRenderState(directState);
        try (RGIRenderer.RecordingRoute route = renderer.createRecordingRoute(target.backend)) {
            try (RGIRenderer.RecordingScope scope = route.open()) {
                renderer.prepareShader(recordedShader);
                renderer.prepareRenderState(recordedState);
                direct.clear();
                target.clear();
                try (RGIRenderer.RecordingSuspension ignored = scope.suspend()) {
                    assertSame(direct.backend, renderer.getRGI());
                    assertTrue(direct.calls.isEmpty());
                    assertTrue(target.calls.isEmpty(), "Suspending must not seal, execute or flush commands");
                    renderer.renderMesh(mesh, 0, 1, null);
                    assertSame(directShader, direct.consumedShader);
                    assertSame(directState, direct.consumedState);
                    renderer.prepareShader(nextDirectShader);
                    direct.clear();
                }
                assertTrue(direct.calls.isEmpty());
                assertTrue(target.calls.isEmpty(), "Resuming must only change facade pointers");
                assertSame(target.backend, renderer.getRGI());
                renderer.renderMesh(mesh, 0, 1, null);
                assertSame(recordedShader, target.consumedShader);
                assertSame(recordedState, target.consumedState);
            }
            renderer.renderMesh(mesh, 0, 1, null);
            assertSame(nextDirectShader, direct.consumedShader);
            assertSame(directState, direct.consumedState);
        }
    }

    @Test
    void failingDeviceBoundaryResumesRecorderThenOuterFinallyRestoresDevice() {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        direct.failingMethod = "RGIReadFrameBuffer";
        try (RGIRenderer.RecordingRoute route = renderer.createRecordingRoute(target.backend)) {
            assertSame(direct.failure, assertThrows(IllegalStateException.class, () -> {
                try (RGIRenderer.RecordingScope scope = route.open()) {
                    try {
                        try (RGIRenderer.RecordingSuspension ignored = scope.suspend()) {
                            renderer.readFrameBuffer(null, null);
                        }
                    } catch (IllegalStateException failure) {
                        assertSame(target.backend, renderer.getRGI(), "Inner finally must resume the same recorder");
                        throw failure;
                    }
                }
            }));
            assertSame(direct.backend, renderer.getRGI());
            try (RGIRenderer.RecordingScope scope = route.open();
                    RGIRenderer.RecordingSuspension ignored = scope.suspend()) {
                assertSame(direct.backend, renderer.getRGI());
            }
        }
    }

    @Test
    void suspendedScopeStillExclusivelyOwnsFacadeBoundary() {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        try (RGIRenderer.RecordingRoute route = renderer.createRecordingRoute(target.backend);
                RGIRenderer.RecordingRoute other = renderer.createRecordingRoute(target.backend);
                RGIRenderer.RecordingScope scope = route.open();
                RGIRenderer.RecordingSuspension ignored = scope.suspend()) {
            direct.clear();
            target.clear();
            assertThrows(IllegalStateException.class, scope::suspend);
            assertThrows(IllegalStateException.class, route::open);
            assertThrows(IllegalStateException.class, other::open);
            assertThrows(IllegalStateException.class, route::close);
            assertThrows(IllegalStateException.class, other::close);
            assertThrows(IllegalStateException.class, () -> renderer.createRecordingRoute(target.backend));
            assertThrows(IllegalStateException.class, renderer::initialize);
            assertThrows(IllegalStateException.class, renderer::resetGLObjects);
            assertThrows(IllegalStateException.class, renderer::cleanup);
            assertTrue(direct.calls.isEmpty());
            assertTrue(target.calls.isEmpty());
            assertSame(direct.backend, renderer.getRGI());
        }
    }

    @Test
    void outerCloseInvalidatesOutstandingSuspensionWithoutRevivingClosedScope() {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        try (RGIRenderer.RecordingRoute route = renderer.createRecordingRoute(target.backend)) {
            RGIRenderer.RecordingScope old = route.open();
            RGIRenderer.RecordingSuspension pending = old.suspend();
            old.close();
            assertSame(direct.backend, renderer.getRGI());
            assertThrows(IllegalStateException.class, old::suspend);
            try (RGIRenderer.RecordingScope newer = route.open()) {
                pending.close();
                pending.close();
                old.close();
                assertSame(target.backend, renderer.getRGI());
                try (RGIRenderer.RecordingSuspension ignored = newer.suspend()) {
                    assertSame(direct.backend, renderer.getRGI());
                }
            }
        }
    }

    @Test
    void staleSuspensionCannotResumeOverNewSuspension() {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        try (RGIRenderer.RecordingRoute route = renderer.createRecordingRoute(target.backend);
                RGIRenderer.RecordingScope scope = route.open()) {
            RGIRenderer.RecordingSuspension first = scope.suspend();
            first.close();
            assertSame(target.backend, renderer.getRGI());
            try (RGIRenderer.RecordingSuspension second = scope.suspend()) {
                first.close();
                assertSame(direct.backend, renderer.getRGI());
            }
            assertSame(target.backend, renderer.getRGI());
        }
    }

    @Test
    void suspendAndResumeRejectWrongThreadWithoutChangingPointers() throws Exception {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        try (RGIRenderer.RecordingRoute route = renderer.createRecordingRoute(target.backend);
                RGIRenderer.RecordingScope scope = route.open()) {
            offThread(() -> assertThrows(IllegalStateException.class, scope::suspend));
            assertSame(target.backend, renderer.getRGI());
            RGIRenderer.RecordingSuspension token = scope.suspend();
            try {
                offThread(() -> {
                    assertThrows(IllegalStateException.class, token::close);
                    assertThrows(IllegalStateException.class, scope::close);
                });
                assertSame(direct.backend, renderer.getRGI());
            } finally {
                token.close();
            }
            assertSame(target.backend, renderer.getRGI());
            offThread(() -> assertThrows(IllegalStateException.class, token::close));
        }
    }

    @Test
    void obsoleteSuspensionCannotRestorePreviousDeviceGeneration() {
        RecordingRouteTestBackend direct = new RecordingRouteTestBackend();
        RecordingRouteTestBackend target = new RecordingRouteTestBackend();
        RGIRenderer renderer = new RGIRenderer(direct.backend);
        try (RGIRenderer.RecordingRoute oldRoute = renderer.createRecordingRoute(target.backend)) {
            RGIRenderer.RecordingScope oldScope = oldRoute.open();
            RGIRenderer.RecordingSuspension oldToken = oldScope.suspend();
            oldScope.close();
            renderer.resetGLObjects();
            try (RGIRenderer.RecordingRoute newRoute = renderer.createRecordingRoute(target.backend);
                    RGIRenderer.RecordingScope newScope = newRoute.open()) {
                assertThrows(IllegalStateException.class, oldScope::suspend);
                assertThrows(IllegalStateException.class, oldRoute::open);
                oldToken.close();
                assertSame(target.backend, renderer.getRGI());
                try (RGIRenderer.RecordingSuspension ignored = newScope.suspend()) {
                    oldToken.close();
                    assertSame(direct.backend, renderer.getRGI());
                }
                assertSame(target.backend, renderer.getRGI());
            }
        }
    }

    private static void offThread(Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(action, null);
        Thread thread = new Thread(task, "wrong-route-owner");
        thread.start();
        task.get(5, TimeUnit.SECONDS);
        thread.join(5000);
        assertFalse(thread.isAlive());
    }
}
