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

import com.jme3.shader.VarType;

/** Program parameters bound independently of the graphics pipeline and vertex input. */
public interface RGIShaderBindings extends RGIResource {
    /** A parameter value; mutable array/buffer values must remain stable through submission. */
    final class Value {
        public final String name;
        public final VarType type;
        public final Object value;
        public Value(String name, VarType type, Object value) {
            if (name == null || type == null) {
                throw new IllegalArgumentException("Parameter name and type are required");
            }
            this.name = name;
            this.type = type;
            this.value = value;
        }
    }
    /** Immutable binding list. Referenced program and values outlive the binding set. */
    final class Descriptor {
        public final RGIShaderProgram program;
        private final Value[] values;
        public Descriptor(RGIShaderProgram program, Value... values) {
            if (program == null || values == null) {
                throw new IllegalArgumentException("Program and parameters are required");
            }
            this.program = program;
            this.values = values.clone();
            for (Value value : this.values) {
                if (value == null) {
                    throw new IllegalArgumentException("Null parameter");
                }
            }
        }
        public Value[] RGIValues() {
            return values.clone();
        }
    }
}
