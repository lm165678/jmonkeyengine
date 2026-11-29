package com.jme3.renderer.fog;

import com.jme3.scene.Node;
import com.jme3.scene.SceneChangeListener;
import com.jme3.scene.Spatial;
import com.jme3.scene.control.FogVolume;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FogVolumeCatalogTest {
    @Test
    public void reusesCatalogUntilSceneMembershipChanges() {
        ObservedNode root = new ObservedNode();
        Node child = new Node();
        FogVolume fog = new FogVolume();
        child.addControl(fog);
        root.attachChild(child);
        List<Spatial> scenes = List.of(root);
        try (FogVolumeCatalog catalog = new FogVolumeCatalog()) {
            assertEquals(List.of(fog), catalog.refresh(scenes));
            int scans = root.childVisits;
            fog.setEnabled(false);
            assertFalse(catalog.refresh(scenes).get(0).isEnabled());
            fog.setDensity(0.4f);
            fog.setEnabled(true);
            child.move(0f, 0f, 3f);
            assertTrue(catalog.refresh(scenes).get(0).isEnabled());
            assertEquals(0.4f, catalog.refresh(scenes).get(0).getDensity(), 0f);
            assertEquals(scans, root.childVisits);

            root.detachChild(child);
            assertTrue(catalog.refresh(scenes).isEmpty());
            root.attachChild(child);
            assertEquals(List.of(fog), catalog.refresh(scenes));
            child.removeControl(fog);
            assertTrue(catalog.refresh(scenes).isEmpty());
            child.addControl(fog);
            assertEquals(List.of(fog), catalog.refresh(scenes));
            child.setCullHint(Spatial.CullHint.Always);
            assertTrue(catalog.refresh(scenes).isEmpty());
            child.setCullHint(Spatial.CullHint.Inherit);
            assertEquals(List.of(fog), catalog.refresh(scenes));
        }
        assertEquals(0, root.activeListeners);
    }

    @Test
    public void overlappingAttachmentsShareRootListenerAndVolume() {
        ObservedNode root = new ObservedNode();
        ObservedNode second = new ObservedNode();
        Node child = new Node();
        FogVolume fog = new FogVolume();
        child.addControl(fog);
        root.attachChild(child);
        try (FogVolumeCatalog catalog = new FogVolumeCatalog()) {
            assertEquals(List.of(fog), catalog.refresh(List.of(root, child)));
            assertEquals(1, root.activeListeners);
            second.attachChild(child);
            assertEquals(List.of(fog), catalog.refresh(List.of(child)));
            assertEquals(0, root.activeListeners);
            assertEquals(1, second.activeListeners);
            assertTrue(catalog.refresh(List.of()).isEmpty());
            assertEquals(0, second.activeListeners);
        }
    }

    private static class ObservedNode extends Node {
        int childVisits;
        int activeListeners;

        @Override
        public List<Spatial> getChildren() {
            childVisits++;
            return super.getChildren();
        }

        @Override
        public void addSceneChangeListener(SceneChangeListener listener) {
            super.addSceneChangeListener(listener);
            activeListeners++;
        }

        @Override
        public void removeSceneChangeListener(SceneChangeListener listener) {
            super.removeSceneChangeListener(listener);
            activeListeners--;
        }
    }
}
