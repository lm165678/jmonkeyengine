/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.rgi;

import com.jme3.scene.VertexBuffer;

/** Immutable vertex declaration; it contains formats and locations, never buffer contents. */
public final class RGIVertexLayout {
    public static final class Attribute {
        public final int location;
        public final int binding;
        public final VertexBuffer.Type semantic;
        public final VertexBuffer.Format format;
        public final int components;
        public final int stride;
        public final int offset;
        public final int instanceSpan;
        public final boolean normalized;
        public Attribute(int location, int binding, VertexBuffer.Type semantic,
                VertexBuffer.Format format, int components, int stride, int offset,
                int instanceSpan, boolean normalized) {
            if (location < 0 || binding < 0 || semantic == null || format == null
                    || components < 1 || stride < 0 || offset < 0 || instanceSpan < 0) {
                throw new IllegalArgumentException("Invalid vertex declaration");
            }
            this.location = location;
            this.binding = binding;
            this.semantic = semantic;
            this.format = format;
            this.components = components;
            this.stride = stride;
            this.offset = offset;
            this.instanceSpan = instanceSpan;
            this.normalized = normalized;
        }
    }
    private final Attribute[] attributes;
    public RGIVertexLayout(Attribute... attributes) {
        if (attributes == null) {
            throw new IllegalArgumentException("Vertex declaration required");
        }
        this.attributes = attributes.clone();
        for (Attribute attribute : this.attributes) {
            if (attribute == null) {
                throw new IllegalArgumentException("Null vertex declaration");
            }
        }
    }
    public Attribute[] RGIAttributes() {
        return attributes.clone();
    }
}
