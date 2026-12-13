package com.jme3.material;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RenderStateConfigurationTest {
    @Test
    void equalSettersDoNotChangeConfigurationButStillPublishRevisions() {
        RenderState state = new RenderState();
        RenderState saved = state.clone();
        long revision = state.getContentRevision();
        state.setDepthTest(true);
        state.setDepthWrite(true);
        assertTrue(state.getContentRevision() > revision);
        assertTrue(saved.hasSameConfiguration(state));
        state.setDepthWrite(false);
        assertFalse(saved.hasSameConfiguration(state));
    }

    @Test
    void anOverrideFlagIsNotEquivalentToAnInheritedValue() {
        RenderState inherited = RenderState.ADDITIONAL.clone();
        RenderState explicit = inherited.clone();
        explicit.setDepthTest(explicit.isDepthTest());
        assertEquals(inherited, explicit);
        assertFalse(inherited.hasSameConfiguration(explicit));
        RenderState base = new RenderState();
        base.setDepthTest(false);
        assertFalse(base.copyMergedTo(inherited, new RenderState()).isDepthTest());
        assertTrue(base.copyMergedTo(explicit, new RenderState()).isDepthTest());
    }

    @Test
    void inactiveValuesAreStillConfigurationDependencies() {
        RenderState state = new RenderState();
        state.setDepthTest(false);
        RenderState saved = state.clone();
        state.setDepthFunc(RenderState.TestFunction.Always);
        assertEquals(saved, state);
        assertFalse(saved.hasSameConfiguration(state));
        assertFalse(saved.hasSameConfiguration(null));
    }
}
