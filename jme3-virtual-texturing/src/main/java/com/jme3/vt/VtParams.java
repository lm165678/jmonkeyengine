/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.vt;

/** Material parameters shared by the streaming session and the checked-in shader definitions. */
final class VtParams {
    static final String TABLE = "VtTable";
    static final String FEEDBACK = "VtFeedback";
    static final String STACK = "VtStack";
    static final String SPARSE_HITS = "VtSparseHits";
    static final String DIRECT = "VtDirect";
    static final String MASKED_PAGES = "VtMaskedPages";
    static final String INDIRECT_PAGES = "VtIndirectPages";
    static final String FEEDBACK_FRAMES = "VtFeedbackFrames";

    private VtParams() {
    }
}
