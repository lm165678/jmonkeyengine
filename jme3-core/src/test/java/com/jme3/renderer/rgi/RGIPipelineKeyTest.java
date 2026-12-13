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
package com.jme3.renderer.rgi;

import com.jme3.material.RenderState;
import com.jme3.renderer.rgi.RGIGraphicsPipeline.Topology;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.texture.Image;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class RGIPipelineKeyTest {
    private static final String PROFILE = "test-compiler-v1/glsl430/fixed-state-v1";
    private static final String RESOURCE_LAYOUT = "test-layout-v1/no-resources";
    private static final RGIShaderProgram.Stage VERTEX = new RGIShaderProgram.Stage(
            ShaderType.Vertex, "GLSL430", "void main(){gl_Position=vec4(0);}", "#define EXAMPLE 1\n");
    private static final RGIShaderProgram.Stage FRAGMENT = new RGIShaderProgram.Stage(
            ShaderType.Fragment, "GLSL430", "out vec4 color; void main(){color=vec4(1);}", "");

    @Test
    void equalContentIgnoresProgramIdentityAndCanonicalizesDeclarationOrder() {
        RGIShaderProgram handle = new RGIShaderProgram() {
            @Override
            public int hashCode() {
                throw new AssertionError("Native handle identity must not enter the key");
            }

            @Override
            public String toString() {
                throw new AssertionError("Native handle description must not enter the key");
            }
        };
        RGIVertexLayout.Attribute position = attribute(0, VertexBuffer.Type.Position);
        RGIVertexLayout.Attribute normal = attribute(1, VertexBuffer.Type.Normal);
        RGIGraphicsPipeline.Descriptor first = graphics(handle, new RenderState(),
                new RGIVertexLayout(position, normal), Topology.TRIANGLES, 0,
                new Image.Format[]{Image.Format.RGBA8}, Image.Format.Depth, 1);
        RGIGraphicsPipeline.Descriptor second = graphics(null, new RenderState(),
                new RGIVertexLayout(normal, position), Topology.TRIANGLES, 0,
                new Image.Format[]{Image.Format.RGBA8}, Image.Format.Depth, 1);
        RGIPipelineKey a = key(new RGIShaderProgram.Descriptor(VERTEX, FRAGMENT), first);
        RGIPipelineKey b = key(new RGIShaderProgram.Descriptor(FRAGMENT, VERTEX), second);
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertArrayEquals(a.getSha256(), b.getSha256());
        assertEquals(a.toString(), b.toString());
        assertNotEquals(a, null);
        assertNotEquals(a, a.toString());
    }

    static Stream<String> fixedStateFields() {
        return Arrays.stream(RenderState.class.getDeclaredFields())
                .filter(field -> !Modifier.isStatic(field.getModifiers()))
                .map(Field::getName)
                .filter(name -> !name.startsWith("apply") && !name.equals("cachedHashCode")
                        && !name.equals("contentRevision") && !name.equals("changes"));
    }

    @Test
    void mutationGenerationIsNotPartOfThePipelineIdentity() {
        RenderState original = new RenderState();
        RenderState changed = new RenderState();
        changed.setDepthWrite(changed.isDepthWrite());
        assertNotEquals(original.getContentRevision(), changed.getContentRevision());
        changed.getChangeTracker().addListener(() -> { });
        assertEquals(key(original), key(changed));
    }

    @ParameterizedTest(name = "fixed state {0}")
    @MethodSource("fixedStateFields")
    void everyStoredFixedStateFieldChangesTheKey(String fieldName) throws Exception {
        RenderState changed = new RenderState();
        Field field = RenderState.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        Object current = field.get(changed);
        if (field.getType() == boolean.class) {
            field.setBoolean(changed, !(Boolean) current);
        } else if (field.getType() == int.class) {
            field.setInt(changed, ((Integer) current) ^ 0x55);
        } else if (field.getType() == float.class) {
            field.setFloat(changed, ((Float) current) + 0.125f);
        } else if (field.getType().isEnum()) {
            Object[] constants = field.getType().getEnumConstants();
            field.set(changed, constants[0] == current ? constants[1] : constants[0]);
        } else {
            fail("New fixed RenderState field requires canonical-encoding review: " + fieldName);
        }
        assertNotEquals(key(new RenderState()), key(changed), fieldName);
    }

    @Test
    void applyFlagsAndCachedHashAreIgnoredAfterCallerResolvesState() throws Exception {
        RenderState changed = new RenderState();
        for (Field field : RenderState.class.getDeclaredFields()) {
            if (field.getName().startsWith("apply")) {
                field.setAccessible(true);
                field.setBoolean(changed, !field.getBoolean(changed));
            } else if (field.getName().equals("cachedHashCode")) {
                field.setAccessible(true);
                field.setInt(changed, 1234567);
            }
        }
        assertEquals(key(new RenderState()), key(changed));
    }

    @ParameterizedTest
    @ValueSource(strings = {"source", "defines", "language", "stage"})
    void eachShaderInputChangesTheKey(String change) {
        RGIShaderProgram.Stage changed = new RGIShaderProgram.Stage(
                change.equals("stage") ? ShaderType.Geometry : FRAGMENT.type,
                change.equals("language") ? "GLSL450" : FRAGMENT.language,
                change.equals("source") ? FRAGMENT.source + "\n" : FRAGMENT.source,
                change.equals("defines") ? "#define EXTRA 1\n" : FRAGMENT.defines);
        assertNotEquals(key(new RenderState()), key(new RGIShaderProgram.Descriptor(VERTEX, changed), graphics(new RenderState())));
    }

    @ParameterizedTest
    @ValueSource(strings = {"location", "binding", "semantic", "format", "components", "stride", "offset", "span", "normalized"})
    void eachVertexAttributeFieldChangesTheKey(String change) {
        RGIVertexLayout.Attribute changed = new RGIVertexLayout.Attribute(
                change.equals("location") ? 1 : 0,
                change.equals("binding") ? 1 : 0,
                change.equals("semantic") ? VertexBuffer.Type.Normal : VertexBuffer.Type.Position,
                change.equals("format") ? VertexBuffer.Format.Half : VertexBuffer.Format.Float,
                change.equals("components") ? 4 : 3,
                change.equals("stride") ? 24 : 12,
                change.equals("offset") ? 4 : 0,
                change.equals("span") ? 2 : 0,
                change.equals("normalized"));
        RGIGraphicsPipeline.Descriptor descriptor = graphics(null, new RenderState(),
                new RGIVertexLayout(changed), Topology.TRIANGLES, 0,
                new Image.Format[]{Image.Format.RGBA8}, Image.Format.Depth, 1);
        assertNotEquals(key(new RenderState()), key(shaders(), descriptor));
    }

    @ParameterizedTest
    @ValueSource(strings = {"topology", "patch", "samples", "color", "depth", "colorCount", "noDepth"})
    void eachTargetAndAssemblyFieldChangesTheKey(String change) {
        Image.Format[] colors = change.equals("colorCount")
                ? new Image.Format[]{Image.Format.RGBA8, Image.Format.RGBA8}
                : new Image.Format[]{change.equals("color") ? Image.Format.RGBA16F : Image.Format.RGBA8};
        Image.Format depth = change.equals("depth") ? Image.Format.Depth24Stencil8
                : change.equals("noDepth") ? null : Image.Format.Depth;
        RGIGraphicsPipeline.Descriptor descriptor = graphics(null, new RenderState(), layout(),
                change.equals("topology") ? Topology.PATCHES : Topology.TRIANGLES,
                change.equals("patch") ? 3 : 0, colors, depth, change.equals("samples") ? 4 : 1);
        assertNotEquals(key(new RenderState()), key(shaders(), descriptor));
    }

    @Test
    void attachmentOrderAndExplicitCompileLayoutProfilesRemainSignificant() {
        RGIGraphicsPipeline.Descriptor first = graphics(null, new RenderState(), layout(), Topology.TRIANGLES, 0,
                new Image.Format[]{Image.Format.RGBA8, Image.Format.RGBA16F}, null, 1);
        RGIGraphicsPipeline.Descriptor second = graphics(null, new RenderState(), layout(), Topology.TRIANGLES, 0,
                new Image.Format[]{Image.Format.RGBA16F, Image.Format.RGBA8}, null, 1);
        assertNotEquals(key(shaders(), first), key(shaders(), second));
        RGIGraphicsPipeline.Descriptor descriptor = graphics(new RenderState());
        assertNotEquals(key(new RenderState()), RGIPipelineKey.forGraphics(shaders(), descriptor, PROFILE + "2", RESOURCE_LAYOUT));
        assertNotEquals(key(new RenderState()), RGIPipelineKey.forGraphics(shaders(), descriptor, PROFILE, RESOURCE_LAYOUT + "2"));
        assertNotEquals(RGIPipelineKey.forGraphics(shaders(), descriptor, "a", "bc"),
                RGIPipelineKey.forGraphics(shaders(), descriptor, "ab", "c"));
    }

    @Test
    void laterMutationsCannotAlterTheKeyOrItsReturnedDigest() {
        RenderState originalState = new RenderState();
        Image.Format[] colors = {Image.Format.RGBA8};
        RGIShaderProgram.Stage[] stages = {VERTEX, FRAGMENT};
        RGIShaderProgram.Descriptor shaderDescriptor = new RGIShaderProgram.Descriptor(stages);
        RGIGraphicsPipeline.Descriptor descriptor = graphics(null, originalState, layout(), Topology.TRIANGLES,
                0, colors, Image.Format.Depth, 1);
        RGIPipelineKey captured = key(shaderDescriptor, descriptor);
        String identity = captured.toString();
        byte[] expected = captured.getSha256();
        byte[] external = captured.getSha256();
        external[0] ^= 0x55;
        originalState.setWireframe(true);
        descriptor.RGIRenderState().setFrontStencilMask(17);
        colors[0] = Image.Format.RGBA16F;
        descriptor.RGIColorFormats()[0] = Image.Format.RGBA16F;
        stages[0] = FRAGMENT;
        shaderDescriptor.RGIStages()[0] = FRAGMENT;
        assertArrayEquals(expected, captured.getSha256());
        assertEquals(identity, captured.toString());
        assertEquals(captured, key(shaderDescriptor, descriptor));
        assertNotEquals(captured, key(originalState));
    }

    @Test
    void ambiguousStagesAndVertexLocationsAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> key(new RGIShaderProgram.Descriptor(VERTEX, FRAGMENT, VERTEX), graphics(new RenderState())));
        RGIVertexLayout duplicate = new RGIVertexLayout(attribute(0, VertexBuffer.Type.Position),
                attribute(0, VertexBuffer.Type.Normal));
        assertThrows(IllegalArgumentException.class, () -> key(shaders(), graphics(null,
                new RenderState(), duplicate, Topology.TRIANGLES, 0, new Image.Format[0], null, 1)));
        assertThrows(IllegalArgumentException.class, () -> key(shaders(), graphics(null,
                new RenderState(), null, Topology.TRIANGLES, 0, new Image.Format[0], null, 1)));
    }

    @Test
    void fingerprintsAndCanonicalTextRejectLossyOrMissingInput() {
        RGIGraphicsPipeline.Descriptor descriptor = graphics(new RenderState());
        for (String invalid : new String[]{null, "", " \t\n"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> RGIPipelineKey.forGraphics(shaders(), descriptor, invalid, RESOURCE_LAYOUT));
            assertThrows(IllegalArgumentException.class,
                    () -> RGIPipelineKey.forGraphics(shaders(), descriptor, PROFILE, invalid));
        }
        for (String invalid : new String[]{"\ud800", "\udc00", "x\ud800y"}) {
            RGIShaderProgram.Descriptor invalidShaders = new RGIShaderProgram.Descriptor(
                    new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430", invalid, ""));
            assertThrows(IllegalArgumentException.class, () -> key(invalidShaders, descriptor));
        }
        assertNotEquals(RGIPipelineKey.forGraphics(shaders(), descriptor, "profile/\ud83c\udf0d", RESOURCE_LAYOUT),
                RGIPipelineKey.forGraphics(shaders(), descriptor, "profile/?", RESOURCE_LAYOUT));
    }

    @ParameterizedTest
    @ValueSource(strings = {"NaN", "Infinity", "-Infinity"})
    void nonFiniteFixedStateIsRejected(String value) {
        RenderState state = new RenderState();
        state.setPolyOffset(Float.parseFloat(value), 1);
        assertThrows(IllegalArgumentException.class, () -> key(state));
    }

    @Test
    void invalidAttachmentEnumsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> key(shaders(), graphics(null, new RenderState(), layout(),
                Topology.TRIANGLES, 0, new Image.Format[]{null}, null, 1)));
        assertThrows(IllegalArgumentException.class, () -> key(shaders(), graphics(null, new RenderState(), layout(),
                Topology.TRIANGLES, 0, new Image.Format[]{Image.Format.Depth}, null, 1)));
        assertThrows(IllegalArgumentException.class, () -> key(shaders(), graphics(null, new RenderState(), layout(),
                Topology.TRIANGLES, 0, new Image.Format[0], Image.Format.RGBA8, 1)));
    }

    @Test
    void canonicalFloatEncodingPreservesSignedZero() {
        RenderState positive = new RenderState();
        positive.setPolyOffset(1, 0f);
        RenderState negative = new RenderState();
        negative.setPolyOffset(1, -0f);
        assertNotEquals(key(positive), key(negative));
    }

    @Test
    void manifestIsVersionedLocaleIndependentAndFixedWidth() {
        RGIPipelineKey first = key(new RenderState());
        // Independently encoded with UTF-8/struct big-endian primitives to pin schema v1.
        assertEquals("rgi-graphics-v1:sha256:ffa04759af848d14178ad29c150081a2d89ebcfd8c44a2b3fe16a24cb824a857",
                first.toString());
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            RGIPipelineKey second = key(new RenderState());
            assertEquals(first, second);
            assertTrue(first.toString().matches("rgi-graphics-v1:sha256:[0-9a-f]{64}"));
            assertEquals(32, first.getSha256().length);
            assertEquals(1, RGIPipelineKey.ENCODING_VERSION);
        } finally {
            Locale.setDefault(previous);
        }
    }

    private static RGIShaderProgram.Descriptor shaders() {
        return new RGIShaderProgram.Descriptor(VERTEX, FRAGMENT);
    }

    private static RGIVertexLayout.Attribute attribute(int location, VertexBuffer.Type semantic) {
        return new RGIVertexLayout.Attribute(location, 0, semantic, VertexBuffer.Format.Float, 3, 12, 0, 0, false);
    }

    private static RGIVertexLayout layout() {
        return new RGIVertexLayout(attribute(0, VertexBuffer.Type.Position));
    }

    private static RGIGraphicsPipeline.Descriptor graphics(RenderState state) {
        return graphics(null, state, layout(), Topology.TRIANGLES, 0,
                new Image.Format[]{Image.Format.RGBA8}, Image.Format.Depth, 1);
    }

    private static RGIGraphicsPipeline.Descriptor graphics(RGIShaderProgram program, RenderState state,
            RGIVertexLayout layout, Topology topology, int patchVertices,
            Image.Format[] colors, Image.Format depth, int samples) {
        return new RGIGraphicsPipeline.Descriptor(program, layout, state, topology, patchVertices, colors, depth, samples);
    }

    private static RGIPipelineKey key(RenderState state) {
        return key(shaders(), graphics(state));
    }

    private static RGIPipelineKey key(RGIShaderProgram.Descriptor shaders, RGIGraphicsPipeline.Descriptor graphics) {
        return RGIPipelineKey.forGraphics(shaders, graphics, PROFILE, RESOURCE_LAYOUT);
    }
}
