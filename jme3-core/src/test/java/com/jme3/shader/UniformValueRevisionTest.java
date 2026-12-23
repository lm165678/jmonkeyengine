/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.shader;

import com.jme3.math.Matrix4f;
import org.junit.Test;
import static org.junit.Assert.*;

public class UniformValueRevisionTest {
    @Test
    public void repeatedScalarKeepsOwnershipWithoutHidingOverridesOrSamplerChanges() {
        Uniform uniform = new Uniform();
        Integer unit = 0;
        uniform.setValue(VarType.Int, unit);
        long revision = uniform.getValueRevision();
        uniform.clearSetByCurrentMaterial();
        uniform.clearUpdateNeeded();
        uniform.setValue(VarType.Int, unit);
        assertTrue(uniform.isSetByCurrentMaterial());
        assertFalse(uniform.isUpdateNeeded());
        assertEquals(revision, uniform.getValueRevision());
        uniform.setValue(VarType.Int, 2);
        uniform.setValue(VarType.Int, unit);
        assertEquals(unit, uniform.getValue());
        assertNotEquals(revision, uniform.getValueRevision());
        uniform.setTextureHandle(20L);
        uniform.setValue(VarType.Int, unit);
        assertFalse(uniform.hasTextureHandle());
    }

    @Test
    public void acknowledgementDoesNotHideChangesFromAnotherConsumer() {
        Uniform uniform = new Uniform();
        uniform.setValue(VarType.Matrix4, new Matrix4f());
        long first = uniform.getValueRevision();
        uniform.clearUpdateNeeded();
        uniform.setValue(VarType.Matrix4, new Matrix4f());
        assertEquals(first, uniform.getValueRevision());
        uniform.clearValue();
        uniform.clearUpdateNeeded();
        assertNotEquals(first, uniform.getValueRevision());
        uniform.setValue(VarType.Matrix4, new Matrix4f());
        assertEquals(1f, uniform.getMultiData().get(0), 0);
        long restored = uniform.getValueRevision();
        uniform.reset();
        assertNotEquals(restored, uniform.getValueRevision());
    }

    @Test
    public void arrayAndBorrowedDataEditsAdvanceTheRevision() {
        Uniform uniform = new Uniform();
        uniform.setVector4Length(2);
        long allocated = uniform.getValueRevision();
        uniform.setVector4InArray(1, 2, 3, 4, 1);
        assertNotEquals(allocated, uniform.getValueRevision());
        long assigned = uniform.getValueRevision();
        uniform.clearUpdateNeeded();
        uniform.getMultiData().put(4, 9f);
        uniform.markValueChanged();
        assertTrue(uniform.isUpdateNeeded());
        assertNotEquals(assigned, uniform.getValueRevision());
        assertEquals(9f, uniform.getMultiData().get(4), 0);
    }
}
