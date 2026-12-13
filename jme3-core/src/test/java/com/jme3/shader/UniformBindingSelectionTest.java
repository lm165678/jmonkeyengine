/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.shader;

import com.jme3.math.Matrix4f;
import com.jme3.system.NullRenderer;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class UniformBindingSelectionTest {
    @Test
    public void filteredUpdatePreservesOtherValuesAndFullUpdateRestoresThem() {
        Shader shader = new Shader();
        shader.addUniformBinding(UniformBinding.WorldMatrix);
        shader.addUniformBinding(UniformBinding.WorldMatrixInverse);
        Uniform world = shader.getUniform("g_WorldMatrix");
        Uniform inverse = shader.getUniform("g_WorldMatrixInverse");
        UniformBindingManager manager = new UniformBindingManager();
        manager.updateUniformBindings(shader);
        long oldRevision = inverse.getValueRevision();
        int oldLocation = inverse.getLocation();
        Matrix4f transform = new Matrix4f();
        transform.setTranslation(3, 0, 0);
        manager.setWorldMatrix(transform);
        manager.updateUniformBindings(List.of(world));
        assertEquals(3f, world.getMultiData().get(12), 0);
        assertEquals(0f, inverse.getMultiData().get(12), 0);
        assertEquals(oldRevision, inverse.getValueRevision());
        assertEquals(oldLocation, inverse.getLocation());
        manager.updateUniformBindings(shader);
        assertEquals(-3f, inverse.getMultiData().get(12), 0);
    }

    @Test
    public void defaultRendererRetainsEveryAutomaticBinding() {
        Shader shader = new Shader();
        shader.addUniformBinding(UniformBinding.WorldMatrix);
        shader.addUniformBinding(UniformBinding.Time);
        assertSame(shader.getBoundUniformsView(), new NullRenderer().getShaderUniformBindings(shader));
        assertEquals(2, new NullRenderer().getShaderUniformBindings(shader).size());
        assertTrue(shader.getBoundUniformRevision() >= 0);
    }
}
