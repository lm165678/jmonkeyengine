/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.vt;

import com.jme3.material.MaterialParams;

/** Material parameters shared by the streaming session and the checked-in shader definitions. */
final class VtParams {
    static final String TABLE = MaterialParams.VT_TABLE;
    static final String FEEDBACK = MaterialParams.VT_FEEDBACK;
    static final String PAGE_DEBUG = "VtPageDebug";
    static final String STACK = "VtStack";
    static final String SPARSE_HITS = "VtSparseHits";
    static final String DIRECT = "VtDirect";
    static final String MASKED_PAGES = "VtMaskedPages";
    static final String INDIRECT_PAGES = "VtIndirectPages";
    static final String FEEDBACK_FRAMES = "VtFeedbackFrames";

    static final String BITS = "VtBits";
    static final String WORD_COUNT = "WordCount";

    static boolean reserved(String name) {
        return TABLE.equals(name) || FEEDBACK.equals(name) || PAGE_DEBUG.equals(name) || STACK.equals(name)
                || SPARSE_HITS.equals(name) || DIRECT.equals(name) || MASKED_PAGES.equals(name)
                || INDIRECT_PAGES.equals(name) || FEEDBACK_FRAMES.equals(name);
    }

    private VtParams() {
    }
}
