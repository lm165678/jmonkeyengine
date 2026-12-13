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

import com.jme3.material.RenderState;
import com.jme3.renderer.Caps;
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIGpuCompletion;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureCubeMap;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class LegacyDrawProvenanceTest {
    @Test
    void fullViewportDrawAllowsReadbackAndSamplingWithoutDefiningCopyOrLoadContents() {
        Fixture f = new Fixture(false);
        assertThrows(IllegalStateException.class, () -> f.layout.requireReadback(1));
        draw(f.layout, state(), 0, 0, 8, 8, false, 0, 0, 0, 0, 3, 1, Mesh.Mode.Triangles);
        assertDoesNotThrow(() -> f.layout.requireReadback(1));
        assertThrows(IllegalStateException.class, () -> f.layout.require(1));
        assertDoesNotThrow(() -> f.storage.requireSampled(false));
        // A later scissored clear must not promote the same unknown pixels.
        f.layout.clear(1, true, 0, 0, 4, 8);
        assertThrows(IllegalStateException.class, () -> f.layout.require(1));
        f.layout.clear(1, false, 0, 0, 8, 8);
        assertDoesNotThrow(() -> f.layout.require(1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"partialWidth", "partialHeight", "offset", "scissor", "empty",
        "noInstances", "line", "wireframe", "noColor", "cullAll", "blend"})
    void incompleteOrDisabledProducerDoesNotAuthorizeUnknownReadback(String variant) {
        Fixture f = new Fixture(false);
        RenderState state = state();
        int x = 0;
        int width = 8;
        int height = 8;
        int count = 3;
        int instances = 1;
        boolean scissor = false;
        Mesh.Mode mode = Mesh.Mode.Triangles;
        switch (variant) {
            case "partialWidth":
                width = 4;
                break;
            case "partialHeight":
                height = 4;
                break;
            case "offset":
                x = 1;
                break;
            case "scissor":
                scissor = true;
                break;
            case "empty":
                count = 0;
                break;
            case "noInstances":
                instances = 0;
                break;
            case "line":
                mode = Mesh.Mode.Lines;
                break;
            case "wireframe":
                state.setWireframe(true);
                break;
            case "noColor":
                state.setColorWrite(false);
                break;
            case "cullAll":
                state.setFaceCullMode(RenderState.FaceCullMode.FrontAndBack);
                break;
            case "blend":
                state.setBlendMode(RenderState.BlendMode.Alpha);
                break;
            default:
                fail("Unknown test variant");
        }
        draw(f.layout, state, x, 0, width, height, scissor, 0, 0, 4, 8, count, instances, mode);
        assertThrows(IllegalStateException.class, () -> f.layout.requireReadback(1));
        assertThrows(IllegalStateException.class, () -> f.layout.require(1));
    }

    @Test
    void fullScissorIsAcceptedButUnknownDepthDependencyIsNotInvented() {
        Fixture f = new Fixture(true);
        RenderState state = state();
        state.setDepthTest(true);
        assertThrows(IllegalStateException.class,
                () -> draw(f.layout, state, 0, 0, 8, 8, true, -1, -1, 10, 10, 3, 1, Mesh.Mode.Triangles));
        assertThrows(IllegalStateException.class, () -> f.layout.requireReadback(1));
        f.layout.clear(2, false, 0, 0, 8, 8);
        draw(f.layout, state, 0, 0, 8, 8, true, -1, -1, 10, 10, 3, 1, Mesh.Mode.Triangles);
        assertDoesNotThrow(() -> f.layout.requireReadback(1));
        assertThrows(IllegalStateException.class, () -> f.layout.require(1));
    }

    @Test
    void partialClearAndNoProducingDrawRemainUnknown() {
        Fixture f = new Fixture(false);
        assertThrows(IllegalStateException.class, () -> f.storage.requireSampled(false));
        f.layout.clear(1, true, 0, 0, 4, 8);
        assertThrows(IllegalStateException.class, () -> f.layout.requireReadback(1));
        assertThrows(IllegalStateException.class, () -> f.layout.require(1));
        assertThrows(IllegalStateException.class, () -> f.storage.requireSampled(false));
    }

    @Test
    void partialAtlasRasterAllowsSamplingButNeverDefinesUnwrittenPixels() {
        Fixture f = new Fixture(false);
        draw(f.layout, state(), 2, 1, 4, 5, true, 3, 2, 2, 3, 3, 1, Mesh.Mode.Triangles);
        assertDoesNotThrow(() -> f.storage.requireSampled(false));
        assertThrows(IllegalStateException.class, () -> f.layout.require(1));
        assertThrows(IllegalStateException.class, () -> f.layout.requireReadback(1));
        assertThrows(IllegalStateException.class, () -> f.storage.requireSampled(true));
        f.storage.generatedMipmaps();
        assertThrows(IllegalStateException.class, () -> f.storage.requireSampled(true));
        assertThrows(IllegalStateException.class, () -> f.layout.require(1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"zeroWidth", "zeroHeight", "outsideViewport", "emptyClip", "outsideClip",
        "noIntersection", "noPrimitive", "noInstances", "colorDisabled", "cullAll", "blend"})
    void noEffectiveRasterDestinationCannotAuthorizeSampling(String variant) {
        Fixture f = new Fixture(false);
        RenderState state = state();
        int x = 1;
        int width = 4;
        int height = 4;
        int clipX = 0;
        int clipWidth = 8;
        int count = 3;
        int instances = 1;
        switch (variant) {
            case "zeroWidth":
                width = 0;
                break;
            case "zeroHeight":
                height = 0;
                break;
            case "outsideViewport":
                x = 8;
                break;
            case "emptyClip":
                clipWidth = 0;
                break;
            case "outsideClip":
                clipX = 8;
                break;
            case "noIntersection":
                clipX = 6;
                clipWidth = 2;
                break;
            case "noPrimitive":
                count = 2;
                break;
            case "noInstances":
                instances = 0;
                break;
            case "colorDisabled":
                state.setColorWrite(false);
                break;
            case "cullAll":
                state.setFaceCullMode(RenderState.FaceCullMode.FrontAndBack);
                break;
            case "blend":
                state.setBlendMode(RenderState.BlendMode.Alpha);
                break;
            default:
                fail("Unknown test variant");
        }
        draw(f.layout, state, x, 1, width, height, true, clipX, 0, clipWidth, 8,
                count, instances, Mesh.Mode.Triangles);
        assertThrows(IllegalStateException.class, () -> f.storage.requireSampled(false));
        assertThrows(IllegalStateException.class, () -> f.layout.require(1));
    }

    @Test
    void partialRasterIsPerFaceAndMipAndValidPrimitiveNeedNotFillTriangles() {
        TextureCubeMap cube = new TextureCubeMap(8, 8, Image.Format.RGBA8);
        LegacyRenderTargets.Storage storage = new LegacyRenderTargets.Storage(cube.getImage(), Texture.Type.CubeMap, 65536);
        for (int face = 0; face < 5; face++) {
            storage.recordColorRaster(0, face, -1);
        }
        assertThrows(IllegalStateException.class, () -> storage.requireSampled(false));
        storage.recordColorRaster(0, 5, -1);
        assertDoesNotThrow(() -> storage.requireSampled(false));
        assertThrows(IllegalStateException.class, () -> storage.requireSampled(true));
        assertThrows(IllegalStateException.class, () -> storage.require(0, 0, -1, -1));
        for (Mesh.Mode mode : new Mesh.Mode[]{Mesh.Mode.Points, Mesh.Mode.Lines, Mesh.Mode.LineLoop, Mesh.Mode.LineStrip}) {
            Fixture f = new Fixture(false);
            draw(f.layout, state(), 1, 1, 2, 2, false, 0, 0, 0, 0, 2, 1, mode);
            assertDoesNotThrow(() -> f.storage.requireSampled(false));
            assertThrows(IllegalStateException.class, () -> f.layout.requireReadback(1));
        }
    }

    @Test
    void drawProvenanceIsPerCubeFaceAndMipAndDoesNotPropagateGeneratedMips() {
        TextureCubeMap cube = new TextureCubeMap(8, 8, Image.Format.RGBA8);
        LegacyRenderTargets.Storage storage = new LegacyRenderTargets.Storage(cube.getImage(), Texture.Type.CubeMap, 65536);
        storage.recordColorDraw(0, 2, -1);
        assertDoesNotThrow(() -> storage.requireColorReadback(0, 2, -1));
        assertThrows(IllegalStateException.class, () -> storage.requireColorReadback(0, 3, -1));
        assertThrows(IllegalStateException.class, () -> storage.requireColorReadback(1, 2, -1));
        storage.generatedMipmaps();
        assertThrows(IllegalStateException.class, () -> storage.requireColorReadback(1, 2, -1));
        assertThrows(IllegalStateException.class, () -> storage.requireSampled(false));
    }

    @Test
    void ambiguousMrtDrawCannotInventOutputsForEveryAttachment() {
        Texture2D first = new Texture2D(8, 8, Image.Format.RGBA8);
        Texture2D second = new Texture2D(8, 8, Image.Format.RGBA8);
        LegacyRenderTargets.Storage a = new LegacyRenderTargets.Storage(first.getImage(), Texture.Type.TwoDimensional, 65536);
        LegacyRenderTargets.Storage b = new LegacyRenderTargets.Storage(second.getImage(), Texture.Type.TwoDimensional, 65536);
        FrameBuffer target = new FrameBuffer(8, 8, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(first));
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(second));
        target.setMultiTarget(true);
        LegacyRenderTargets.Layout layout = new LegacyRenderTargets.Layout(
                LegacyFrameBufferSnapshot.capture(target, (image, type) -> image == first.getImage() ? a : b), false);
        draw(layout, state(), 0, 0, 8, 8, false, 0, 0, 0, 0, 3, 1, Mesh.Mode.Triangles);
        assertThrows(IllegalStateException.class, () -> layout.requireReadback(1));
        target.setTargetIndex(1);
        LegacyRenderTargets.Layout selected = new LegacyRenderTargets.Layout(
                LegacyFrameBufferSnapshot.capture(target, (image, type) -> image == first.getImage() ? a : b), false);
        draw(selected, state(), 0, 0, 8, 8, false, 0, 0, 0, 0, 3, 1, Mesh.Mode.Triangles);
        assertDoesNotThrow(() -> selected.requireReadback(1));
        assertThrows(IllegalStateException.class, () -> a.requireColorReadback(0, -1, -1));
        assertThrows(IllegalStateException.class, () -> selected.require(1));
    }

    @Test
    void renderbufferProductionAlsoRemainsSeparateFromInitialization() {
        FrameBuffer target = new FrameBuffer(8, 8, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        LegacyRenderTargets.Layout layout = new LegacyRenderTargets.Layout(
                LegacyFrameBufferSnapshot.capture(target, (image, type) -> { throw new AssertionError(); }), false);
        draw(layout, state(), 0, 0, 8, 8, false, 0, 0, 0, 0, 3, 1, Mesh.Mode.TriangleStrip);
        assertDoesNotThrow(() -> layout.requireReadback(1));
        assertThrows(IllegalStateException.class, () -> layout.require(1));
    }

    @Test
    void ordinaryRecordedDrawThenReadbackDoesNotInsertAClear() {
        Mock calls = new Mock();
        GLRenderer renderer = new GLRenderer(calls.proxy(GL4.class), calls.proxy(GLExt.class), calls.proxy(GLFbo.class));
        renderer.initialize();
        renderer.getCaps().add(Caps.OpenGL43);
        OpenGLDrv driver = (OpenGLDrv) renderer.getRGI();
        LegacyRecordingPlayback playback = new LegacyRecordingPlayback(driver);
        LegacyRecordingSession session = playback.createRecordingSession(Thread.currentThread());
        LegacyRecordingBackend backend = new LegacyRecordingBackend(session, driver.RGIGetCaps(), driver.RGIGetLimits(),
                driver.RGIIsLinearizeSrgbImages(), 1024, 1024 * 1024);
        backend.setOutputTarget(playback.declareCallerOwnedOutput(null, 8, 8, 1));
        backend.setReadbackHost(prefix -> {
            RGIGpuCompletion token = prefix.tryExecuteTrackedResources(driver, playback);
            assertNotNull(token);
            driver.RGIRetireGpuCompletion(token);
            playback.drainRetiredResources();
        });
        ByteBuffer result = BufferUtils.createByteBuffer(256);
        try {
            FrameBuffer target = new FrameBuffer(8, 8, 1);
            target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(new Texture2D(8, 8, Image.Format.RGBA8)));
            target.setMipMapsGenerationHint(false);
            RGICommandList list = backend.newCommandList();
            backend.begin(list);
            backend.RGISetFrameBuffer(target);
            RGIRenderer frontend = new RGIRenderer(backend);
            Shader shader = new Shader();
            shader.addSource(Shader.ShaderType.Vertex, "vertex", "attribute vec3 inPosition; void main() {}", "", "GLSL100");
            shader.addSource(Shader.ShaderType.Fragment, "fragment", "void main() {}", "", "GLSL100");
            Mesh mesh = new Mesh();
            mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0});
            frontend.prepareRenderState(state());
            frontend.prepareShader(shader);
            frontend.renderMesh(mesh, 0, 1, null);
            backend.RGIReadFrameBuffer(target, result);
            assertEquals(1, calls.draws);
            assertEquals(1, calls.reads);
            assertEquals(0, calls.clears);
            assertEquals(7, result.get(0));
            backend.cancel();
        } finally {
            BufferUtils.destroyDirectBuffer(result);
            backend.close();
            playback.close();
            renderer.cleanup();
        }
    }

    private static RenderState state() {
        RenderState state = new RenderState();
        state.setDepthTest(false);
        state.setDepthWrite(false);
        state.setFaceCullMode(RenderState.FaceCullMode.Off);
        return state;
    }

    private static void draw(LegacyRenderTargets.Layout layout, RenderState state,
            int x, int y, int width, int height, boolean scissor,
            int clipX, int clipY, int clipWidth, int clipHeight, int count, int instances, Mesh.Mode topology) {
        layout.recordDraw(state, topology, count, instances, x, y, width, height,
                scissor, clipX, clipY, clipWidth, clipHeight);
    }

    private static final class Fixture {
        final LegacyRenderTargets.Storage storage;
        final LegacyRenderTargets.Layout layout;

        Fixture(boolean depth) {
            Image image = new Image(Image.Format.RGBA8, 8, 8, (ByteBuffer) null, ColorSpace.Linear);
            storage = new LegacyRenderTargets.Storage(image, Texture.Type.TwoDimensional, 65536);
            FrameBuffer target = new FrameBuffer(8, 8, 1);
            target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(new Texture2D(image)));
            if (depth) {
                target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
            }
            layout = new LegacyRenderTargets.Layout(LegacyFrameBufferSnapshot.capture(target, (source, type) -> storage), false);
        }
    }

    private static final class Mock implements InvocationHandler {
        final LegacyUniformCaptureTest.Recording legacy = new LegacyUniformCaptureTest.Recording();
        int draws;
        int clears;
        int reads;

        <T> T proxy(Class<T> type) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, this));
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            switch (method.getName()) {
                case "glClientWaitSync":
                    return GL4.GL_ALREADY_SIGNALED;
                case "glGetUniformfv":
                case "glGetUniformiv":
                    return null;
                case "glDrawArrays":
                    draws++;
                    break;
                case "glClear":
                    clears++;
                    break;
                case "glReadPixels":
                    assertEquals(1, draws);
                    reads++;
                    ByteBuffer result = (ByteBuffer) args[6];
                    for (int i = 0; i < result.capacity(); i++) {
                        result.put(i, (byte) 7);
                    }
                    return null;
                default:
                    break;
            }
            return legacy.invoke(proxy, method, args);
        }
    }
}
