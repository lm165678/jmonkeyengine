package com.jme3.renderer;

import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.post.WorldSettings;
import com.jme3.shader.Shader;
import com.jme3.shader.Uniform;
import com.jme3.shader.UniformBinding;
import com.jme3.shader.UniformBindingManager;
import com.jme3.util.clone.Cloner;
import java.io.ByteArrayOutputStream;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class LightmapPlaybackTest {
    @Test
    public void persistedWorldIsIndependentOfTheEditorAndOtherViews() throws Exception {
        WorldSettings world = new WorldSettings();
        ColorRGBA tint = new ColorRGBA(.5f, 1f, 2f, 0f);
        world.setLightmapIndirect(1.5f, tint);
        tint.r = 0f;
        world.getLightmapIndirectColor().g = 0f;
        WorldSettings clone = new Cloner().clone(world);
        clone.setLightmapIndirect(0f, ColorRGBA.White);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new BinaryExporter().save(world, bytes);
        WorldSettings loaded = (WorldSettings) new BinaryImporter().load(bytes.toByteArray());
        assertEquals(1.5f, loaded.getLightmapIndirectIntensity(), 0f);
        assertEquals(new ColorRGBA(.5f, 1f, 2f, 1f), loaded.getLightmapIndirectColor());
        ViewPort main = new ViewPort("main", new Camera(32, 32));
        ViewPort other = new ViewPort("preview", new Camera(32, 32));
        WorldSettings.applyLightmapIndirect(main, loaded);
        WorldSettings.applyLightmapIndirect(other, clone);
        assertEquals(new Vector3f(.75f, 1.5f, 3f), main.lightmapMultiplier);
        assertEquals(Vector3f.ZERO, other.lightmapMultiplier);
        WorldSettings.applyLightmapIndirect(main, null);
        assertEquals(Vector3f.UNIT_XYZ, main.lightmapMultiplier);
        assertEquals(Vector3f.ZERO, other.lightmapMultiplier);
    }

    @Test
    public void filteredUniformUpdatesAndReset() {
        Shader shader = new Shader();
        shader.addUniformBinding(UniformBinding.GiLightmapMultiplier);
        Uniform multiplier = shader.getUniform("g_GiLightmapMultiplier");
        UniformBindingManager bindings = new UniformBindingManager();
        Vector3f rgb = new Vector3f(.7f, .4f, 1.5f);
        bindings.updateUniformBindings(List.of(multiplier), rgb);
        assertEquals(rgb, multiplier.getValue());
        long revision = multiplier.getValueRevision();
        bindings.updateUniformBindings(List.of(multiplier), rgb);
        assertEquals(revision, multiplier.getValueRevision());
        rgb.set(0, 0, 0);
        bindings.updateUniformBindings(List.of(multiplier), rgb);
        assertEquals(Vector3f.ZERO, multiplier.getValue());
        bindings.updateUniformBindings(shader);
        assertEquals(Vector3f.UNIT_XYZ, multiplier.getValue());
    }

    @Test
    public void rejectsInvalidGainsWithoutChangingThePreviousState() {
        WorldSettings world = new WorldSettings();
        for (float invalid : new float[]{-1f, Float.NaN, Float.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> world.setLightmapIndirect(invalid, ColorRGBA.White));
            assertThrows(IllegalArgumentException.class,
                    () -> world.setLightmapIndirect(0f, new ColorRGBA(1, invalid, 1, 1)));
        }
        assertThrows(IllegalArgumentException.class,
                () -> world.setLightmapIndirect(Float.MAX_VALUE, new ColorRGBA(1, 1, 2, 1)));
        assertEquals(1f, world.getLightmapIndirectIntensity(), 0f);
        assertEquals(ColorRGBA.White, world.getLightmapIndirectColor());
    }
}
