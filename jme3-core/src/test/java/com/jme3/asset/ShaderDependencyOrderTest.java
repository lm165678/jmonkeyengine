/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.asset;

import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.shader.plugins.GLSLLoader;
import com.jme3.shader.plugins.ShaderAssetKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShaderDependencyOrderTest {
    @Test
    @SuppressWarnings("unchecked") // ShaderAssetKey retains its legacy raw AssetKey API.
    void nodeFragmentsKeepSharedDependenciesBeforeBothUsers() {
        DesktopAssetManager manager = new DesktopAssetManager(false);
        manager.registerLocator(null, ClasspathLocator.class);
        manager.registerLoader(GLSLLoader.class, "frag", "glsllib");
        Object loaded = manager.loadAsset(new ShaderAssetKey("ShaderOrder/root.frag", false));
        assertInstanceOf(Map.class, loaded);
        Map<?, ?> files = (Map<?, ?>) loaded;
        List<?> order = new ArrayList<>(files.keySet());
        assertTrue(order.indexOf("ShaderOrder/common.glsllib") < order.indexOf("ShaderOrder/first.glsllib"));
        assertTrue(order.indexOf("ShaderOrder/common.glsllib") < order.indexOf("ShaderOrder/second.glsllib"));
        assertEquals(4, order.size());
        String main = (String) files.get("[main]");
        assertTrue(main.contains("#extension GL_ARB_shader_texture_lod : enable"));
        assertTrue(main.contains("void main()"));
        assertFalse(main.contains("null"));
        assertFalse(((String) files.get("ShaderOrder/first.glsllib")).contains("#import"));
    }

    @Test
    @SuppressWarnings("unchecked") // ShaderAssetKey retains its legacy raw AssetKey API.
    void ordinaryInjectedSourcesRetainDependencyOrder() {
        DesktopAssetManager manager = new DesktopAssetManager(false);
        manager.registerLocator(null, ClasspathLocator.class);
        manager.registerLoader(GLSLLoader.class, "frag", "glsllib");
        String source = (String) manager.loadAsset(new ShaderAssetKey("ShaderOrder/root.frag", true));
        assertTrue(source.indexOf("float sharedValue()") < source.indexOf("float firstValue()"));
        assertTrue(source.indexOf("float sharedValue()") < source.indexOf("float secondValue()"));
        assertEquals(source.indexOf("float sharedValue()"), source.lastIndexOf("float sharedValue()"));
    }
}
