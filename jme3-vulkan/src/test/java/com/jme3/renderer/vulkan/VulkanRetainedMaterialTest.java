/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.material.Material;
import com.jme3.material.MaterialDef;
import com.jme3.material.TechniqueDef;
import com.jme3.material.logic.DefaultTechniqueDefLogic;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Box;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.system.NullRenderer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VulkanRetainedMaterialTest {
    @Test
    void sampledVariantsRecoverWithoutLosingNumericOrMeshInvalidation() {
        Geometry geometry = geometry();
        Material material = geometry.getMaterial();
        Texture2D a = new Texture2D(new Image(Image.Format.RGBA8, 1, 1,
                BufferUtils.createByteBuffer(4), ColorSpace.Linear));
        Texture2D b = new Texture2D(new Image(Image.Format.RGBA8, 1, 1,
                BufferUtils.createByteBuffer(4), ColorSpace.Linear));
        material.setTexture("ColorMap", a);
        try (VulkanRetainedMaterial saved = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            saved.captureDrawInputs(geometry);
            material.setTexture("ColorMap", b);
            assertTrue(saved.canRetainSampledVariant());
            assertFalse(saved.matchesTrackedInputs(geometry, manager));
            material.setColor("Color", ColorRGBA.Blue.clone());
            assertFalse(saved.canRetainSampledVariant());
            material.setColor("Color", ColorRGBA.Red.clone());
            assertTrue(saved.canRetainSampledVariant());
            material.setTexture("ColorMap", a);
            assertTrue(saved.matchesTrackedInputs(geometry, manager));
            assertFalse(saved.canRetainSampledVariant());
            material.setTexture("ColorMap", b);
            geometry.getMesh().getBuffer(com.jme3.scene.VertexBuffer.Type.Position).setUpdateNeeded();
            assertFalse(saved.canRetainSampledVariant());
        }
    }

    @Test
    void notifiedValuesAreReconciledBeforeDrawConsumption() {
        var values = new com.jme3.util.ListMap<String, com.jme3.material.MatParam>();
        var first = org.mockito.Mockito.spy(new com.jme3.material.MatParam(VarType.Float, "A", 1f));
        var second = org.mockito.Mockito.spy(new com.jme3.material.MatParam(VarType.Float, "B", 2f));
        values.put("A", first);
        values.put("B", second);
        try (VulkanMaterialInputs inputs = new VulkanMaterialInputs(values)) {
            first.setValue(3f);
            second.setValue(4f);
            first.setValue(1f);
            org.mockito.Mockito.clearInvocations(first, second);
            assertFalse(inputs.matches());
            org.mockito.Mockito.verifyNoInteractions(first, second);
            second.setValue(2f);
            org.mockito.Mockito.clearInvocations(first, second);
            assertTrue(inputs.matches());
            assertTrue(inputs.matches());
            org.mockito.Mockito.verifyNoInteractions(first, second);
            values.remove("A");
            assertFalse(inputs.matches());
            values.put("A", first);
            org.mockito.Mockito.clearInvocations(first, second);
            assertTrue(inputs.matches());
            org.mockito.Mockito.verifyNoInteractions(first, second);
        }
    }

    @Test
    void mismatchingForeignReplacementStillPublishesItsLaterRestoration() {
        Material material = geometry().getMaterial();
        var foreign = new com.jme3.material.MatParam(VarType.Vector4, "Color", ColorRGBA.Blue.clone());
        try (VulkanMaterialInputs inputs = new VulkanMaterialInputs(material)) {
            material.getParamsMap().put("Color", foreign);
            assertFalse(inputs.matches());
            foreign.setValue(ColorRGBA.Red.clone());
            assertTrue(inputs.matches());
            foreign.setValue(ColorRGBA.Green.clone());
            assertFalse(inputs.matches());
            material.getParamsMap().remove("Color");
            material.setColor("Color", ColorRGBA.Red.clone());
            assertTrue(inputs.matches());
            foreign.setValue(ColorRGBA.Blue.clone());
            assertTrue(inputs.matches());
        }
    }

    @Test
    void ownedParameterReplacementsUseTheirExistingNamedNotification() throws ReflectiveOperationException {
        Material material = geometry().getMaterial();
        var tracker = com.jme3.material.MatParam.class.getDeclaredField("changes");
        tracker.setAccessible(true);
        try (VulkanMaterialInputs inputs = new VulkanMaterialInputs(material)) {
            assertNull(tracker.get(material.getParam("Color")));
            for (int i = 0; i < 16; i++) {
                material.clearParam("Color");
                material.setColor("Color", ColorRGBA.Red.clone());
                assertTrue(inputs.matches());
                assertNull(tracker.get(material.getParam("Color")));
            }
            material.getParam("Color").setValue(ColorRGBA.Blue.clone());
            assertFalse(inputs.matches());
            material.getParam("Color").setValue(ColorRGBA.Red.clone());
            assertTrue(inputs.matches());
            // Foreign insertions need their own value source in addition to the map.
            var foreign = new com.jme3.material.MatParam(VarType.Vector4, "Color", ColorRGBA.Red.clone());
            material.getParamsMap().put("Color", foreign);
            assertTrue(inputs.matches());
            assertNotNull(tracker.get(foreign));
            foreign.setValue(ColorRGBA.Green.clone());
            assertFalse(inputs.matches());
        }
    }

    @Test
    void overrideValueAcknowledgementCannotConsumeImageInvalidation() {
        for (boolean captureMesh : new boolean[] {false, true}) {
            Geometry geometry = geometry();
            Image image = new Image(Image.Format.RGBA8, 1, 1,
                    BufferUtils.createByteBuffer(4), ColorSpace.Linear);
            com.jme3.material.MatParamOverride texture = new com.jme3.material.MatParamOverride(
                    VarType.Texture2D, "ColorMap", new Texture2D(image));
            com.jme3.material.MatParamOverride color = new com.jme3.material.MatParamOverride(
                    VarType.Vector4, "Color", ColorRGBA.Red.clone());
            geometry.addMatParamOverride(texture);
            geometry.addMatParamOverride(color);
            geometry.updateGeometricState();
            try (VulkanRetainedMaterial saved = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
                if (captureMesh) {
                    saved.captureDrawInputs(geometry);
                }
                color.setValue(ColorRGBA.Blue.clone());
                color.setValue(ColorRGBA.Red.clone());
                assertTrue(saved.matchesTrackedInputs(geometry, manager));
                image.setUpdateNeeded();
                image.clearUpdateNeeded();
                color.setValue(ColorRGBA.Red.clone());
                assertFalse(saved.matchesTrackedInputs(geometry, manager));
                assertFalse(saved.matchesTrackedInputs(geometry, manager));
            }
        }
    }

    @Test
    void materialEditsDoNotRevalidateUnchangedWorldOverrides() {
        Geometry geometry = geometry();
        com.jme3.material.MatParamOverride override = org.mockito.Mockito.spy(
                new com.jme3.material.MatParamOverride(VarType.Vector4, "Color", ColorRGBA.Green.clone()));
        geometry.addMatParamOverride(override);
        geometry.updateGeometricState();
        try (VulkanRetainedMaterial saved = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            assertTrue(saved.matchesTrackedInputs(geometry, manager));
            org.mockito.Mockito.clearInvocations(override);
            geometry.getMaterial().setColor("Color", ColorRGBA.Blue.clone());
            geometry.getMaterial().setColor("Color", ColorRGBA.Red.clone());
            assertTrue(saved.matchesTrackedInputs(geometry, manager));
            org.mockito.Mockito.verify(override, org.mockito.Mockito.never()).isEnabled();
            override.setEnabled(false);
            assertFalse(saved.matchesTrackedInputs(geometry, manager));
        }
    }

    @Test
    void scopedBindingReplacementValidatesOnlyPublishedNames() {
        com.jme3.util.ListMap<String, com.jme3.material.MatParam> values =
                org.mockito.Mockito.spy(new com.jme3.util.ListMap<String, com.jme3.material.MatParam>());
        values.put("A", new com.jme3.material.MatParam(VarType.Float, "A", 1f));
        values.put("B", new com.jme3.material.MatParam(VarType.Float, "B", 2f));
        try (VulkanMaterialInputs inputs = new VulkanMaterialInputs(values)) {
            values.remove("A");
            values.put("A", new com.jme3.material.MatParam(VarType.Float, "A", 1f));
            org.mockito.Mockito.<Object>clearInvocations(values);
            assertTrue(inputs.matches());
            org.mockito.Mockito.verify(values, org.mockito.Mockito.never()).get("A");
            org.mockito.Mockito.verify(values, org.mockito.Mockito.never()).get("B");
            org.mockito.Mockito.verify(values, org.mockito.Mockito.never()).getValue(org.mockito.ArgumentMatchers.anyInt());
            org.mockito.Mockito.<Object>clearInvocations(values);
            assertTrue(inputs.matches());
            org.mockito.Mockito.verifyNoInteractions(values);
        }
    }

    @Test
    void namedBindingQueueDetectsEqualSizeMembershipAndForeignValueEdits() {
        com.jme3.util.ListMap<String, com.jme3.material.MatParam> values = new com.jme3.util.ListMap<>();
        values.put("A", new com.jme3.material.MatParam(VarType.Float, "A", 1f));
        values.put("B", new com.jme3.material.MatParam(VarType.Float, "B", 2f));
        try (VulkanMaterialInputs inputs = new VulkanMaterialInputs(values)) {
            values.remove("A");
            values.put("C", new com.jme3.material.MatParam(VarType.Float, "C", 1f));
            assertFalse(inputs.matches());
            values.remove("C");
            com.jme3.material.MatParam restored = new com.jme3.material.MatParam(VarType.Float, "A", 1f);
            values.put("A", restored);
            assertTrue(inputs.matches());
            restored.setValue(3f);
            assertFalse(inputs.matches());
            restored.setValue(1f);
            assertTrue(inputs.matches());
            values.put("A", new com.jme3.material.MatParam(VarType.Int, "A", 1));
            assertFalse(inputs.matches());
        }
    }

    @Test
    void inheritedMeshAccessorsUseNotificationsButCustomAccessorsKeepValidation() {
        Geometry geometry = geometry();
        try (VulkanRetainedMaterial saved = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            saved.captureDrawInputs(geometry);
            assertTrue(saved.hasTrackedDrawInputs());
            assertTrue(saved.matchesTrackedInputs(geometry, manager));
            geometry.getMesh().setMode(com.jme3.scene.Mesh.Mode.Points);
            assertFalse(saved.matchesTrackedInputs(geometry, manager));
        }
        geometry.setMesh(new Box(1, 1, 1) {
            @Override
            public int getInstanceCount() {
                return super.getInstanceCount();
            }
        });
        try (VulkanRetainedMaterial saved = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            saved.captureDrawInputs(geometry);
            assertFalse(saved.hasTrackedDrawInputs());
            assertTrue(saved.matchesTrackedInputs(geometry, manager));
        }
    }

    @Test
    void standardMeshStructurePublishesAndClonesDoNotCopyListeners() {
        com.jme3.scene.Mesh mesh = new com.jme3.scene.Mesh();
        mesh.setBuffer(com.jme3.scene.VertexBuffer.Type.Position, 3,
                new float[] {0, 0, 0, 1, 0, 0, 0, 1, 0});
        Geometry geometry = geometry();
        geometry.setMesh(mesh);
        int[] edits = {0};
        mesh.getDrawChanges().addListener(() -> edits[0]++);
        try (VulkanRetainedMaterial saved = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            saved.captureDrawInputs(geometry);
            for (int i = 0; i < 1000; i++) {
                mesh.updateCounts();
                mesh.setMode(com.jme3.scene.Mesh.Mode.Triangles);
                assertTrue(saved.matchesTrackedInputs(geometry, manager));
            }
            assertEquals(0, edits[0]);
            mesh.clone().setMode(com.jme3.scene.Mesh.Mode.Points);
            mesh.deepClone().setMode(com.jme3.scene.Mesh.Mode.Points);
            new com.jme3.util.clone.Cloner().clone(mesh).setMode(com.jme3.scene.Mesh.Mode.Points);
            assertEquals(0, edits[0]);
            assertTrue(saved.matchesTrackedInputs(geometry, manager));
            mesh.setBuffer(com.jme3.scene.VertexBuffer.Type.TexCoord, 2, new float[] {0, 0, 1, 0, 0, 1});
            assertEquals(1, edits[0]);
            assertFalse(saved.matchesTrackedInputs(geometry, manager));
        }
        try (VulkanRetainedMaterial saved = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            saved.captureDrawInputs(geometry);
            mesh.setMode(com.jme3.scene.Mesh.Mode.Points);
            assertFalse(saved.matchesTrackedInputs(geometry, manager));
        }
        try (VulkanRetainedMaterial saved = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            saved.captureDrawInputs(geometry);
            mesh.getBuffer(com.jme3.scene.VertexBuffer.Type.Position).setUpdateNeeded();
            assertFalse(saved.matchesTrackedInputs(geometry, manager));
        }
    }

    @Test
    void lodBindingsAreCopiedAndReplacementInvalidatesTrackedMesh() {
        com.jme3.scene.Mesh mesh = new com.jme3.scene.Mesh();
        mesh.setBuffer(com.jme3.scene.VertexBuffer.Type.Position, 3,
                new float[] {0, 0, 0, 1, 0, 0, 0, 1, 0});
        mesh.setBuffer(com.jme3.scene.VertexBuffer.Type.Index, 3, new short[] {0, 1, 2});
        com.jme3.scene.VertexBuffer original = mesh.getBuffer(com.jme3.scene.VertexBuffer.Type.Index);
        com.jme3.scene.VertexBuffer replacement = original.clone();
        com.jme3.scene.VertexBuffer[] levels = {original};
        mesh.setLodLevels(levels);
        Geometry geometry = geometry();
        geometry.setMesh(mesh);
        try (VulkanRetainedMaterial saved = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            saved.captureDrawInputs(geometry);
            levels[0] = replacement;
            assertSame(original, mesh.getLodLevel(0));
            assertTrue(saved.matchesTrackedInputs(geometry, manager));
            mesh.setLodLevels(levels);
            assertSame(replacement, mesh.getLodLevel(0));
            assertFalse(saved.matchesTrackedInputs(geometry, manager));
        }
    }

    @Test
    void stableSharedInputsDoNotReadMaterialMappingsAgainUntilNotified() {
        class CountingMaterial extends Material {
            int mappingReads;
            CountingMaterial(MaterialDef definition) {
                super(definition);
            }
            @Override
            public com.jme3.util.ListMap<String, com.jme3.material.MatParam> getParamsMap() {
                mappingReads++;
                return super.getParamsMap();
            }
        }
        CountingMaterial material = new CountingMaterial(geometry().getMaterial().getMaterialDef());
        material.setColor("Color", ColorRGBA.Red.clone());
        try (VulkanMaterialInputs inputs = new VulkanMaterialInputs(material)) {
            int reads = material.mappingReads;
            for (int i = 0; i < 1000; i++) {
                assertTrue(inputs.matches());
            }
            assertEquals(reads, material.mappingReads);
            material.getParam("Color").setValue(ColorRGBA.Blue.clone());
            assertFalse(inputs.matches());
            reads = material.mappingReads;
            assertFalse(inputs.matches());
            assertEquals(reads, material.mappingReads);
            material.getParam("Color").setValue(ColorRGBA.Red.clone());
            assertTrue(inputs.matches());
            material.getParamsMap().entrySet().iterator().next().setValue(
                    new com.jme3.material.MatParam(VarType.Vector4, "Color", ColorRGBA.Blue.clone()));
            assertFalse(inputs.matches());
        }
    }

    @Test
    void concentratedParameterBurstsStayBoundedAndPublishTheirLatestState() {
        com.jme3.util.ListMap<String, com.jme3.material.MatParam> values = new com.jme3.util.ListMap<>();
        com.jme3.material.MatParam[] parameters = new com.jme3.material.MatParam[2048];
        Float initial = 0f;
        Float changed = 1f;
        for (int i = 0; i < parameters.length; i++) {
            parameters[i] = new com.jme3.material.MatParam(VarType.Float, "P" + i, initial);
            values.put(parameters[i].getName(), parameters[i]);
        }
        try (VulkanMaterialInputs inputs = new VulkanMaterialInputs(values)) {
            java.util.concurrent.atomic.AtomicInteger notifications = new java.util.concurrent.atomic.AtomicInteger();
            inputs.changes().addListener(notifications::incrementAndGet);
            for (int burst = 0; burst < 8; burst++) {
                for (com.jme3.material.MatParam parameter : parameters) {
                    parameter.setValue(changed);
                    parameter.setValue(initial);
                }
            }
            assertEquals(1, notifications.get());
            assertTrue(inputs.matches());
            parameters[parameters.length - 1].setValue(changed);
            assertEquals(2, notifications.get());
            assertFalse(inputs.matches());
        }
    }

    @Test
    void materialQueueIsSharedAndCoalescedUntilItsNextConsumption() {
        Material material = geometry().getMaterial();
        VulkanMaterialInputs.Cache cache = new VulkanMaterialInputs.Cache();
        try (VulkanMaterialInputs first = cache.acquire(material);
                VulkanMaterialInputs second = cache.acquire(material)) {
            assertSame(first, second);
            java.util.concurrent.atomic.AtomicInteger notifications = new java.util.concurrent.atomic.AtomicInteger();
            first.changes().addListener(notifications::incrementAndGet);
            material.getParam("Color").setValue(ColorRGBA.Blue.clone());
            material.getParam("Color").setValue(ColorRGBA.Green.clone());
            assertEquals(1, notifications.get());
            assertFalse(first.matches());
            material.getParam("Color").setValue(ColorRGBA.Red.clone());
            // Failed validation consumed the prior edits; a restore must publish anew.
            assertEquals(2, notifications.get());
            assertTrue(second.matches());
            assertTrue(first.matches());
            // A new edit after consumption must publish again, even in the same frame.
            material.getParam("Color").setValue(ColorRGBA.Blue.clone());
            assertEquals(3, notifications.get());
            assertFalse(first.matches());
            assertFalse(second.matches());
        }
    }

    @Test
    void differentPassInputStatesDoNotOverwriteEachOther() {
        Material material = geometry().getMaterial();
        VulkanMaterialInputs.Cache cache = new VulkanMaterialInputs.Cache();
        try (VulkanMaterialInputs red = cache.acquire(material)) {
            material.setColor("Color", ColorRGBA.Blue.clone());
            try (VulkanMaterialInputs blue = cache.acquire(material)) {
                assertNotSame(red, blue);
                assertFalse(red.matches());
                assertTrue(blue.matches());
                material.clearParam("Color");
                material.setColor("Color", ColorRGBA.Red.clone());
                assertTrue(red.matches());
                assertFalse(blue.matches());
            }
            assertTrue(red.matches());
        }
    }

    @Test
    void retiringOneDrawKeepsSharedInputsAliveForOtherDraws() {
        Geometry geometry = geometry();
        Shader shader = new Shader();
        VulkanMaterialInputs.Cache cache = new VulkanMaterialInputs.Cache();
        VulkanRetainedMaterial first = new VulkanRetainedMaterial(geometry, manager, shader, Set.of("m_Color"), cache);
        try (VulkanRetainedMaterial second = new VulkanRetainedMaterial(geometry, manager, shader,
                Set.of("m_Color"), cache)) {
            first.close();
            first.close();
            assertTrue(second.matchesInputs(geometry, manager));
            geometry.getMaterial().getParam("Color").setValue(ColorRGBA.Blue.clone());
            assertFalse(second.matchesInputs(geometry, manager));
        } finally {
            first.close();
        }
    }

    @Test
    void repeatedNotificationsUseBoundedSlotsAndConsumeTheLatestValues() {
        Geometry geometry = geometry();
        Material material = geometry.getMaterial();
        material.getMaterialDef().addMaterialParam(VarType.Float, "Amount", null);
        material.setFloat("Amount", .5f);
        try (VulkanRetainedMaterial saved = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            saved.captureDrawInputs(geometry);
            for (int i = 0; i < 200; i++) {
                material.setFloat("Amount", i);
                material.clearParam("Color");
                material.setColor("Color", ColorRGBA.Red.clone());
            }
            material.setFloat("Amount", .5f);
            assertTrue(saved.matchesInputs(geometry, manager));
            for (int i = 0; i < 200; i++) {
                material.getParam("Color").setValue(ColorRGBA.Blue.clone());
            }
            assertFalse(saved.matchesInputs(geometry, manager));
        }
    }

    @Test
    void readOnlyMaterialEqualityPreservesTrackedInputMappings() {
        Material first = geometry().getMaterial();
        Material second = first.clone();
        long version = first.getParamsMap().getContentRevision();
        assertTrue(version >= 0);
        assertTrue(first.contentEquals(second));
        assertEquals(version, first.getParamsMap().getContentRevision());
        second.setColor("Color", ColorRGBA.Blue.clone());
        assertFalse(first.contentEquals(second));
        assertEquals(version, first.getParamsMap().getContentRevision());
    }

    @Test
    void equivalentReplacementTransfersSubscriptionToTheLiveParameter() {
        Geometry geometry = geometry();
        Material material = geometry.getMaterial();
        var original = material.getParam("Color");
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            material.clearParam("Color");
            material.setColor("Color", ColorRGBA.Red.clone());
            assertTrue(state.matchesInputs(geometry, manager));
            // Old scoped parameters no longer invalidate this draw or stay subscribed.
            original.setValue(ColorRGBA.Blue.clone());
            assertTrue(state.matchesInputs(geometry, manager));
            material.getParam("Color").setValue(ColorRGBA.Green.clone());
            assertFalse(state.matchesInputs(geometry, manager));
        }
    }

    @Test
    void completeDrawUnifiesMeshAndMaterialInputsWithoutAcknowledgingFailedValidation() {
        Geometry geometry = geometry();
        Shader shader = new Shader();
        try (VulkanRetainedMaterial saved = new VulkanRetainedMaterial(geometry, manager, shader, Set.of())) {
            saved.captureDrawInputs(geometry);
            assertTrue(saved.matchesInputs(geometry, manager));
            geometry.getMesh().getBuffer(com.jme3.scene.VertexBuffer.Type.Position).setUpdateNeeded();
            geometry.getMaterial().setColor("Color", ColorRGBA.Blue.clone());
            assertFalse(saved.matchesInputs(geometry, manager));
            // Restoring the material must not swallow a pending mesh invalidation.
            geometry.getMaterial().setColor("Color", ColorRGBA.Red.clone());
            assertFalse(saved.matchesInputs(geometry, manager));
            assertFalse(saved.matchesInputs(geometry, manager));
        }
        try (VulkanRetainedMaterial rebuilt = new VulkanRetainedMaterial(geometry, manager, shader, Set.of())) {
            rebuilt.captureDrawInputs(geometry);
            assertTrue(rebuilt.matchesInputs(geometry, manager));
            geometry.setMesh(new Box(2, 1, 1));
            assertFalse(rebuilt.matchesInputs(geometry, manager));
        }
    }

    @Test
    void scalarAssignmentsInvalidateWithoutMaterialSetterAndCanRestore() {
        Geometry geometry = geometry();
        Material material = geometry.getMaterial();
        material.getMaterialDef().addMaterialParam(VarType.Float, "Amount", null);
        material.setFloat("Amount", 0.5f);
        var amount = material.getParam("Amount");
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            assertTrue(state.matchesInputs(geometry, manager));
            amount.setValue(0.75f);
            assertFalse(state.matchesInputs(geometry, manager));
            amount.setValue(0.5f);
            assertTrue(state.matchesInputs(geometry, manager));
            assertTrue(state.matchesInputs(geometry, manager));
            amount.setValue(null);
            assertFalse(state.matchesInputs(geometry, manager));
        }
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            assertTrue(state.matchesInputs(geometry, manager));
            amount.setValue(0.5f);
            assertFalse(state.matchesInputs(geometry, manager));
        }
    }

    @Test
    void layoutRevisionStillChecksEscapedViewsAndCustomUniforms() {
        Geometry geometry = geometry();
        Shader shader = new Shader();
        var color = shader.getUniform("m_Color");
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, shader, Set.of("m_Color"))) {
            color.setValue(VarType.Vector4, ColorRGBA.Green);
            assertTrue(state.matchesInputs(geometry, manager));
            shader.getUniformMap().entrySet().iterator().next().setValue(new com.jme3.shader.Uniform());
            assertFalse(state.matchesInputs(geometry, manager));
        }
        class CustomUniform extends com.jme3.shader.Uniform {
            void changeProtectedBinding() {
                binding = com.jme3.shader.UniformBinding.CameraPosition;
            }
        }
        CustomUniform custom = new CustomUniform();
        shader.getUniformMap().put("m_Color", custom);
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, shader, Set.of("m_Color"))) {
            assertTrue(state.matchesInputs(geometry, manager));
            custom.changeProtectedBinding();
            assertFalse(state.matchesInputs(geometry, manager));
        }
    }

    @Test
    void builtInPictureUsesTrackedGeometryButUnknownSubclassesStillFallBack() {
        assertTrue(VulkanRetainedMaterial.trackedGeometry(new com.jme3.ui.Picture("post")));
        assertFalse(VulkanRetainedMaterial.trackedGeometry(new com.jme3.ui.Picture("custom") { }));
        assertFalse(VulkanRetainedMaterial.trackedGeometry(new Geometry("custom") { }));
    }

    @Test
    void repeatedPassStatesKeepInputsButChangedOverridesInvalidate() {
        Geometry geometry = geometry();
        var state = geometry.getMaterial().getAdditionalRenderState();
        state.setDepthTest(false);
        state.setDepthWrite(false);
        try (VulkanRetainedMaterial saved = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            state.setDepthTest(false);
            state.setDepthWrite(false);
            assertTrue(saved.matchesInputs(geometry, manager));
            state.setDepthWrite(true);
            assertFalse(saved.matchesInputs(geometry, manager));
            state.setDepthWrite(false);
            assertTrue(saved.matchesInputs(geometry, manager));
            state.setDepthFunc(com.jme3.material.RenderState.TestFunction.Always);
            assertFalse(saved.matchesInputs(geometry, manager));
        }
    }

    @Test
    void generatedNodeShadersRetainDrawsOnlyAfterOrdinaryVariantSelection() {
        Geometry geometry = geometry();
        TechniqueDef definition = geometry.getMaterial().getActiveTechnique().getDef();
        definition.setShaderNodes(new java.util.ArrayList<>());
        assertTrue(VulkanRetainedMaterial.eligibleInputs(geometry, manager));
        assertFalse(VulkanRetainedMaterial.eligible(geometry, manager));
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            assertTrue(state.matchesInputs(geometry, manager));
            definition.setShaderNodes(new java.util.ArrayList<>());
            assertFalse(state.matchesInputs(geometry, manager));
        }
    }

    @Test
    void lightingMayRetainInputsButMustNotSkipDynamicTechniqueCallbacks() {
        Geometry geometry = geometry();
        TechniqueDef definition = geometry.getMaterial().getActiveTechnique().getDef();
        definition.setLogic(new com.jme3.material.logic.SinglePassLightingLogic(definition));
        assertTrue(VulkanRetainedMaterial.eligibleInputs(geometry, manager));
        assertFalse(VulkanRetainedMaterial.eligible(geometry, manager));
        definition.setLogic(new com.jme3.material.logic.SinglePassAndImageBasedLightingLogic(definition));
        assertTrue(VulkanRetainedMaterial.eligibleInputs(geometry, manager));
        assertFalse(VulkanRetainedMaterial.eligible(geometry, manager));
        definition.setLogic(new DefaultTechniqueDefLogic(definition) { });
        assertTrue(VulkanRetainedMaterial.eligibleInputs(geometry, manager));
        assertFalse(VulkanRetainedMaterial.eligible(geometry, manager));
    }

    private final RenderManager manager = new RenderManager(new NullRenderer() {
        @Override
        public EnumSet<Caps> getCaps() {
            return EnumSet.allOf(Caps.class);
        }
    });

    private Geometry geometry() {
        MaterialDef definition = new MaterialDef(null, "Retained test");
        definition.addMaterialParam(VarType.Vector4, "Color", null);
        definition.addMaterialParamTexture(VarType.Texture2D, "ColorMap", ColorSpace.Linear, null);
        TechniqueDef technique = new TechniqueDef("Default", 0);
        technique.setShaderFile("test.vert", "test.frag", "GLSL100", "GLSL100");
        technique.setLogic(new DefaultTechniqueDefLogic(technique));
        definition.addTechniqueDef(technique);
        Material material = new Material(definition);
        material.setColor("Color", ColorRGBA.Red.clone());
        material.selectTechnique("Default", manager);
        Geometry geometry = new Geometry("test", new Box(1, 1, 1));
        geometry.setMaterial(material);
        geometry.updateGeometricState();
        return geometry;
    }

    @Test
    void restoredMaterialBindingsReuseValuesButActualChangesStillInvalidate() {
        Geometry geometry = geometry();
        Material material = geometry.getMaterial();
        Texture2D texture = new Texture2D(new Image(Image.Format.RGBA8, 1, 1,
                BufferUtils.createByteBuffer(4), ColorSpace.Linear));
        material.setTexture("ColorMap", texture);
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            // Scoped bindings can remove and reinsert equal values in a new order.
            material.clearParam("Color");
            material.setColor("Color", ColorRGBA.Red.clone());
            material.clearParam("ColorMap");
            material.setTexture("ColorMap", texture);
            assertFalse(state.matches(geometry, manager));
            assertTrue(state.matchesInputs(geometry, manager));
            material.setColor("Color", ColorRGBA.Blue.clone());
            assertFalse(state.matchesInputs(geometry, manager));
            material.setColor("Color", ColorRGBA.Red.clone());
            assertTrue(state.matchesInputs(geometry, manager));
            texture.setWrap(Texture.WrapMode.Repeat);
            assertFalse(state.matchesInputs(geometry, manager));
        }
    }

    @Test
    void reboundInputsStillTrackImageContentsAndParameterMembership() {
        Geometry geometry = geometry();
        Material material = geometry.getMaterial();
        Image image = new Image(Image.Format.RGBA8, 1, 1, BufferUtils.createByteBuffer(4), ColorSpace.Linear);
        material.setTexture("ColorMap", new Texture2D(image));
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            material.clearParam("Color");
            assertFalse(state.matchesInputs(geometry, manager));
            material.setColor("Color", ColorRGBA.Red.clone());
            assertTrue(state.matchesInputs(geometry, manager));
            image.setUpdateNeeded();
            image.clearUpdateNeeded();
            assertFalse(state.matchesInputs(geometry, manager));
        }
    }

    @Test
    void publicShaderMapAndUniformRemovalCannotBypassInvalidation() {
        Geometry geometry = geometry();
        Shader shader = new Shader();
        shader.addUniformBinding(com.jme3.shader.UniformBinding.WorldMatrix);
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, shader, Set.of("g_WorldMatrix"))) {
            assertTrue(state.matches(geometry, manager));
            shader.getUniformMap().clear();
            assertFalse(state.matches(geometry, manager));
            assertTrue(shader.getUniformMap().isEmpty());
        }
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, shader, Set.of())) {
            geometry.getMaterial().getActiveTechnique().getDef().getShaderProgramNames()
                    .put(Shader.ShaderType.Vertex, "replacement.vert");
            assertFalse(state.matches(geometry, manager));
        }
    }

    @Test
    void cachedSlotsFollowReorderingButRejectSameNameReplacementsAndBindingChanges() {
        Geometry geometry = geometry();
        Shader shader = new Shader();
        shader.getUniform("m_Unused");
        var color = shader.getUniform("m_Color");
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, shader, Set.of("m_Color"))) {
            shader.removeUniform("m_Unused");
            assertTrue(state.matchesInputs(geometry, manager));
            assertTrue(state.matchesInputs(geometry, manager));
            color.setBinding(com.jme3.shader.UniformBinding.CameraPosition);
            assertFalse(state.matchesInputs(geometry, manager));
            color.setBinding(null);
            assertTrue(state.matchesInputs(geometry, manager));
            shader.removeUniform("m_Color");
            shader.getUniform("m_Color");
            assertFalse(state.matchesInputs(geometry, manager));
        }
    }

    @Test
    void numericArraysRequireExplicitUpdateNotification() {
        Geometry geometry = geometry();
        Material material = geometry.getMaterial();
        material.getMaterialDef().addMaterialParam(VarType.FloatArray, "Values", null);
        float[] values = {1, 2, 3};
        material.setParam("Values", VarType.FloatArray, values);
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            assertTrue(state.matches(geometry, manager));
            values[1] = 4;
            assertTrue(state.matches(geometry, manager), "Unannounced alias writes are not polled");
            material.getParam("Values").markValueUpdated();
            assertFalse(state.matches(geometry, manager));
        }
    }

    @Test
    void notifiedColorInvalidatesButTranslationDoesNot() {
        Geometry geometry = geometry();
        assertTrue(VulkanRetainedMaterial.eligible(geometry, manager));
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            assertTrue(state.matches(geometry, manager));
            geometry.move(2, 0, 0);
            geometry.updateGeometricState();
            assertTrue(state.matches(geometry, manager));
            ((ColorRGBA) geometry.getMaterial().getParamValue("Color")).g = .25f;
            assertTrue(state.matches(geometry, manager), "Publish the mutation before drawing");
            geometry.getMaterial().getParam("Color").markValueUpdated();
            assertFalse(state.matches(geometry, manager));
        }
    }

    @Test
    void imageUpdateAndSamplerMutationInvalidateIndependentSnapshots() {
        Geometry geometry = geometry();
        Image image = new Image(Image.Format.RGBA8, 1, 1, BufferUtils.createByteBuffer(4), ColorSpace.Linear);
        Texture2D texture = new Texture2D(image);
        geometry.getMaterial().setTexture("ColorMap", texture);
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            assertTrue(state.matches(geometry, manager));
            image.setUpdateNeeded();
            image.clearUpdateNeeded();
            assertFalse(state.matches(geometry, manager));
        }
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            assertTrue(state.matches(geometry, manager));
            texture.setWrap(Texture.WrapMode.Repeat);
            assertFalse(state.matches(geometry, manager));
        }
    }

    @Test
    void changingLogicOrCachePolicyInvalidatesPreviouslyEligibleInputs() {
        Geometry geometry = geometry();
        TechniqueDef definition = geometry.getMaterial().getActiveTechnique().getDef();
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            assertTrue(state.matchesInputs(geometry, manager));
            definition.setLogic(new DefaultTechniqueDefLogic(definition) { });
            assertFalse(state.matchesInputs(geometry, manager));
        }
        definition.setDrawCachePolicy(com.jme3.material.logic.TechniqueDrawCache.byRevision(() -> 0L));
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            assertTrue(state.matchesInputs(geometry, manager));
            definition.setDrawCachePolicy(null);
            assertFalse(state.matchesInputs(geometry, manager));
        }
    }

    @Test
    void stateAndTechniqueChangesInvalidateAndMirroringIsNotJustAMatrixChange() {
        Geometry geometry = geometry();
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            geometry.setLocalScale(-1, 1, 1);
            geometry.updateGeometricState();
            assertFalse(state.matches(geometry, manager));
        }
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            geometry.getMaterial().getAdditionalRenderState().setColorWrite(false);
            assertFalse(state.matches(geometry, manager));
        }
        try (VulkanRetainedMaterial state = new VulkanRetainedMaterial(geometry, manager, new Shader(), Set.of())) {
            geometry.getMaterial().getActiveTechnique().getDef().setNoRender(true);
            assertFalse(state.matches(geometry, manager));
            assertFalse(VulkanRetainedMaterial.eligible(geometry, manager));
        }
    }
}
