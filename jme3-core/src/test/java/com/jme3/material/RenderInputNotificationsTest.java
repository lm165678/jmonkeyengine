/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.material;

import com.jme3.math.ColorRGBA;
import com.jme3.renderer.rgi.RGIResourceDependencies;
import com.jme3.shader.VarType;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.Texture3D;
import com.jme3.texture.TextureArray;
import com.jme3.texture.TextureCubeMap;
import com.jme3.util.ChangeTracker;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RenderInputNotificationsTest {
    @Test
    void notificationDispatchPreservesFailuresAndSubscriptionSnapshots() {
        ChangeTracker changes = new ChangeTracker();
        AtomicInteger calls = new AtomicInteger();
        RuntimeException firstFailure = new IllegalStateException("first");
        Runnable failing = () -> {
            throw firstFailure;
        };
        changes.addListener(failing);
        assertSame(firstFailure, assertThrows(RuntimeException.class, changes::invalidate));
        changes.removeListener(failing);
        Runnable replacement = calls::incrementAndGet;
        Runnable[] replacing = new Runnable[1];
        replacing[0] = () -> {
            changes.removeListener(replacing[0]);
            changes.addListener(replacement);
        };
        changes.addListener(replacing[0]);
        changes.invalidate();
        assertEquals(0, calls.get());
        changes.invalidate();
        assertEquals(1, calls.get());
        changes.addListener(failing);
        RuntimeException secondFailure = new IllegalArgumentException("second");
        changes.addListener(() -> {
            throw secondFailure;
        });
        assertSame(firstFailure, assertThrows(RuntimeException.class, changes::invalidate));
        assertEquals(2, calls.get());
        assertArrayEquals(new Throwable[] {secondFailure}, firstFailure.getSuppressed());
    }

    @Test
    void wrapNotificationsObserveCommittedValues() {
        for (Texture texture : new Texture[] {new Texture2D(), new Texture3D(),
                new TextureArray(), new TextureCubeMap()}) {
            Texture.WrapMode[] expected = {Texture.WrapMode.Repeat};
            AtomicInteger calls = new AtomicInteger();
            texture.getChangeTracker().addListener(() -> {
                assertEquals(expected[0], texture.getWrap(Texture.WrapAxis.S));
                calls.incrementAndGet();
            });
            texture.setWrap(Texture.WrapAxis.S, expected[0]);
            assertEquals(1, calls.get());
            expected[0] = Texture.WrapMode.MirroredRepeat;
            texture.setWrap(expected[0]);
            assertEquals(2, calls.get());
            assertEquals(expected[0], texture.getWrap(Texture.WrapAxis.T));
            texture.setWrap(expected[0]);
            assertEquals(2, calls.get());
            assertThrows(IllegalArgumentException.class, () -> texture.setWrap((Texture.WrapMode) null));
            assertEquals(2, calls.get());
        }
    }

    @Test
    void readOnlyLayoutsKeepTrackedVersionsAndLegacyMutableAccessFallsBack() {
        TechniqueDef definition = new TechniqueDef("tracked", 0);
        long revision = definition.getDrawLayoutRevision();
        assertTrue(revision >= 0);
        assertTrue(definition.getShaderProgramNamesView().isEmpty());
        assertTrue(definition.getShaderProgramLanguagesView().isEmpty());
        assertTrue(definition.getWorldBindingsView().isEmpty());
        assertEquals(revision, definition.getDrawLayoutRevision());
        assertThrows(UnsupportedOperationException.class, () -> definition.getWorldBindingsView().add(
                com.jme3.shader.UniformBinding.WorldMatrix));
        definition.addWorldParam("WorldMatrix");
        assertNotEquals(revision, definition.getDrawLayoutRevision());
        definition.getWorldBindings().clear();
        assertEquals(-1, definition.getDrawLayoutRevision());
        com.jme3.shader.Shader shader = new com.jme3.shader.Shader();
        revision = shader.getBoundUniformRevision();
        assertTrue(shader.getBoundUniformsView().isEmpty());
        assertEquals(revision, shader.getBoundUniformRevision());
        shader.addUniformBinding(com.jme3.shader.UniformBinding.WorldMatrix);
        assertNotEquals(revision, shader.getBoundUniformRevision());
        assertThrows(UnsupportedOperationException.class, () -> shader.getBoundUniformsView().clear());
        shader.getBoundUniforms().clear();
        assertEquals(-1, shader.getBoundUniformRevision());
    }

    @Test
    void materialPublishesOneCallbackButKeepsEveryEditVisibleToReaders() {
        MaterialDef definition = new MaterialDef(null, "source batch");
        definition.addMaterialParam(VarType.Float, "Amount", null);
        definition.addMaterialParam(VarType.Vector4, "Color", null);
        Material material = new Material(definition);
        material.setFloat("Amount", .5f);
        material.setColor("Color", ColorRGBA.Red.clone());
        ChangeTracker changes = material.getInputChangeTracker();
        AtomicInteger notifications = new AtomicInteger();
        changes.addListener(notifications::incrementAndGet);
        long initial = changes.getRevision();
        material.setFloat("Amount", .7f);
        long first = changes.getRevision();
        material.setColor("Color", ColorRGBA.Blue.clone());
        material.clearParam("Amount");
        material.setFloat("Amount", .5f);
        assertEquals(1, notifications.get());
        assertTrue(first > initial);
        assertTrue(changes.getRevision() > first);
        changes.acknowledge();
        material.getParam("Amount").setValue(.8f);
        assertEquals(2, notifications.get());
        Material clone = material.clone();
        assertNotSame(changes, clone.getInputChangeTracker());
        clone.setFloat("Amount", .3f);
        assertEquals(2, notifications.get());
    }

    @Test
    void materialOwnedValuesReuseTheBindingTrackerAcrossReplacement() throws ReflectiveOperationException {
        MaterialDef definition = new MaterialDef(null, "owned inputs");
        definition.addMaterialParam(VarType.Float, "Amount", null);
        Material material = new Material(definition);
        material.setFloat("Amount", .5f);
        MatParam original = material.getParam("Amount");
        ChangeTracker binding = material.getParamValueChangeTracker(original);
        AtomicInteger notifications = new AtomicInteger();
        binding.addListener(notifications::incrementAndGet);
        original.setValue(.5f);
        assertEquals(0, notifications.get());
        original.setValue(.75f);
        assertEquals(1, notifications.get());
        material.clearParam("Amount");
        material.setFloat("Amount", .75f);
        MatParam replacement = material.getParam("Amount");
        assertSame(binding, material.getParamValueChangeTracker(replacement));
        int before = notifications.get();
        original.setValue(2f);
        assertEquals(before, notifications.get());
        replacement.setValue(1f);
        assertEquals(before + 1, notifications.get());
        var field = MatParam.class.getDeclaredField("changes");
        field.setAccessible(true);
        assertNull(field.get(replacement), "Owned replacements must not allocate a private tracker");
        Material clone = material.clone();
        assertNotSame(binding, clone.getParamValueChangeTracker(clone.getParam("Amount")));
        clone.getParam("Amount").setValue(3f);
        assertEquals(before + 1, notifications.get());
    }

    @Test
    void standaloneAndForeignParametersKeepIndependentNotifications() {
        MaterialDef definition = new MaterialDef(null, "foreign inputs");
        definition.addMaterialParam(VarType.Float, "Amount", null);
        Material material = new Material(definition);
        MatParam parameter = new MatParam(VarType.Float, "Amount", .5f);
        material.getParamsMap().put("Amount", parameter);
        ChangeTracker source = parameter.getChangeTracker();
        assertSame(source, material.getParamValueChangeTracker(parameter));
        long version = source.getRevision();
        parameter.setValue(1f);
        assertNotEquals(version, source.getRevision());
    }

    @Test
    void listenerChangesDuringNotificationApplyToTheNextPublication() {
        ChangeTracker changes = new ChangeTracker();
        StringBuilder calls = new StringBuilder();
        Runnable second = () -> calls.append('B');
        Runnable third = () -> calls.append('C');
        Runnable first = () -> {
            calls.append('A');
            changes.removeListener(second);
            changes.addListener(third);
        };
        changes.addListener(first);
        changes.addListener(second);
        changes.invalidate();
        assertEquals("AB", calls.toString());
        calls.setLength(0);
        changes.invalidate();
        assertEquals("AC", calls.toString());
        changes.removeListener(first);
        calls.setLength(0);
        changes.invalidate();
        assertEquals("C", calls.toString());
    }

    @Test
    void settersAndExplicitPublicationInvalidateAllSubscribers() {
        ColorRGBA color = ColorRGBA.Red.clone();
        MatParam parameter = new MatParam(VarType.Vector4, "Color", color);
        try (RGIResourceDependencies a = new RGIResourceDependencies();
                RGIResourceDependencies b = new RGIResourceDependencies()) {
            a.addInput(parameter.getChangeTracker());
            b.addInput(parameter.getChangeTracker());
            long first = a.version();
            long second = b.version();
            color.g = 1;
            assertTrue(a.isCurrent(first), "Unannounced writes must not be scanned");
            parameter.markValueUpdated();
            assertFalse(a.isCurrent(first));
            assertFalse(b.isCurrent(second));
            first = a.version();
            parameter.setValue(color);
            assertFalse(a.isCurrent(first), "Same reference can contain new values");
        }
    }

    @Test
    void clonesHaveIndependentSubscriptionsAndCloseUnsubscribes() {
        MatParam source = new MatParam(VarType.Float, "Amount", 1f);
        AtomicInteger calls = new AtomicInteger();
        source.getChangeTracker().addListener(calls::incrementAndGet);
        source.clone().setValue(2f);
        assertEquals(0, calls.get());
        source.setValue(3f);
        assertEquals(1, calls.get());
        RGIResourceDependencies dependencies = new RGIResourceDependencies();
        dependencies.addInput(source.getChangeTracker());
        dependencies.close();
        assertDoesNotThrow(() -> source.setValue(4f));
    }

    @Test
    void allBuiltInTextureWrapAndSamplerSettersNotify() {
        for (Texture texture : new Texture[]{new Texture2D(), new Texture3D(),
                new TextureArray(), new TextureCubeMap()}) {
            try (RGIResourceDependencies dependencies = new RGIResourceDependencies()) {
                dependencies.addInput(texture.getChangeTracker());
                long version = dependencies.version();
                texture.setWrap(Texture.WrapAxis.S, Texture.WrapMode.Repeat);
                assertFalse(dependencies.isCurrent(version));
                version = dependencies.version();
                texture.setWrap(Texture.WrapMode.MirroredRepeat);
                assertFalse(dependencies.isCurrent(version));
                version = dependencies.version();
                texture.setAnisotropicFilter(4);
                assertFalse(dependencies.isCurrent(version));
                version = dependencies.version();
                texture.clone().setMagFilter(Texture.MagFilter.Nearest);
                assertTrue(dependencies.isCurrent(version));
            }
        }
    }

    @Test
    void listenersAreIdentityBasedAndFailureDoesNotSkipInvalidation() {
        ChangeTracker changes = new ChangeTracker();
        AtomicInteger calls = new AtomicInteger();
        Runnable count = calls::incrementAndGet;
        Runnable fail = () -> { throw new IllegalStateException("test"); };
        changes.addListener(fail);
        changes.addListener(count);
        changes.addListener(count);
        assertThrows(IllegalStateException.class, changes::invalidate);
        assertEquals(1, calls.get());
        changes.removeListener(fail);
        changes.removeListener(count);
        changes.invalidate();
        assertEquals(1, calls.get());
    }
}
