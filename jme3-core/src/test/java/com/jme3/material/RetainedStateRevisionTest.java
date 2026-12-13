/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.material;

import com.jme3.material.logic.DefaultTechniqueDefLogic;
import com.jme3.shader.VarType;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RetainedStateRevisionTest {
    @Test
    void repeatedCompoundStateUpdatesDoNotPublish() {
        RenderState state = new RenderState();
        int[] edits = {0};
        state.getChangeTracker().addListener(() -> edits[0]++);
        state.setPolyOffset(1, 1);
        state.setLineWidth(2);
        state.setCustomBlendFactors(RenderState.BlendFunc.One, RenderState.BlendFunc.Zero,
                RenderState.BlendFunc.One, RenderState.BlendFunc.Zero);
        int changed = edits[0];
        RenderState same = state.clone();
        for (int i = 0; i < 100; i++) {
            state.setPolyOffset(1, 1);
            state.setLineWidth(2);
            state.setCustomBlendFactors(RenderState.BlendFunc.One, RenderState.BlendFunc.Zero,
                    RenderState.BlendFunc.One, RenderState.BlendFunc.Zero);
            state.copyFrom(same);
        }
        assertEquals(changed, edits[0]);
        state.setPolyOffset(0, 0);
        assertEquals(changed + 1, edits[0]);
        state.setPolyOffset(0, 0);
        assertEquals(changed + 1, edits[0]);
    }

    @Test
    void stateNotificationsIgnoreRepeatedValuesButIncludeOverrideFlagsAndCopies() {
        RenderState state = RenderState.ADDITIONAL.clone();
        int[] edits = {0};
        Runnable changed = () -> edits[0]++;
        state.getChangeTracker().addListener(changed);
        state.setDepthWrite(state.isDepthWrite());
        assertEquals(1, edits[0]);
        state.setDepthWrite(state.isDepthWrite());
        assertEquals(1, edits[0]);
        state.clone().setDepthWrite(!state.isDepthWrite());
        assertEquals(1, edits[0]);
        state.copyFrom(RenderState.DEFAULT);
        assertEquals(2, edits[0]);
        RenderState.DEFAULT.copyMergedTo(RenderState.ADDITIONAL, state);
        assertEquals(3, edits[0]);
        state.getChangeTracker().removeListener(changed);
        state.setDepthWrite(false);
        assertEquals(3, edits[0]);
    }

    @Test
    void techniqueNotificationsDoNotTransferToClones() throws Exception {
        TechniqueDef source = new TechniqueDef("Default", 0);
        source.setLogic(new DefaultTechniqueDefLogic(source));
        int[] edits = {0};
        source.getChangeTracker().addListener(() -> edits[0]++);
        TechniqueDef clone = source.clone();
        clone.addWorldParam("ViewProjectionMatrix");
        assertEquals(0, edits[0]);
        source.addWorldParam("ViewProjectionMatrix");
        assertEquals(1, edits[0]);
    }

    @Test
    void equalValuedSetterStillInvalidatesChangedMergeFlags() {
        RenderState state = RenderState.ADDITIONAL.clone();
        long before = state.getContentRevision();
        assertFalse(state.isApplyCullMode());
        state.setFaceCullMode(state.getFaceCullMode());
        assertTrue(state.isApplyCullMode());
        assertTrue(state.getContentRevision() > before);
    }

    @Test
    void copyAndMergeAdvanceDestinationAndDoNotChangeSource() {
        RenderState source = new RenderState();
        source.setBlendMode(RenderState.BlendMode.Alpha);
        RenderState result = new RenderState();
        result.setWireframe(true);
        long sourceVersion = source.getContentRevision();
        long resultVersion = result.getContentRevision();
        result.copyFrom(source);
        assertTrue(result.getContentRevision() > resultVersion);
        resultVersion = result.getContentRevision();
        source.copyMergedTo(RenderState.ADDITIONAL, result);
        assertTrue(result.getContentRevision() > resultVersion);
        assertEquals(sourceVersion, source.getContentRevision());
    }

    @Test
    void techniqueSelectorAndShaderDefinitionMutationsInvalidate() {
        TechniqueDef def = new TechniqueDef("Default", 0);
        long version = def.getContentRevision();
        def.setLogic(new DefaultTechniqueDefLogic(def));
        assertTrue(def.getContentRevision() > version);
        version = def.getContentRevision();
        def.addShaderParamDefine("Color", VarType.Vector4, "COLOR");
        assertTrue(def.getContentRevision() > version);
        version = def.getContentRevision();
        def.setShaderPrologue("#define TEST 1\n");
        assertTrue(def.getContentRevision() > version);
        version = def.getContentRevision();
        def.setNoRender(true);
        assertTrue(def.getContentRevision() > version);
    }
}
