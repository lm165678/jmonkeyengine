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

import com.jme3.shader.Shader.ShaderType;

/** Device-owned shader stages. Creation consumes source strings on the render thread. */
public interface RGIShaderProgram extends RGIResource {
    /** Immutable source-stage description; imports must already be expanded. */
    final class Stage {
        public final ShaderType type;
        public final String language;
        public final String source;
        public final String defines;
        public Stage(ShaderType type, String language, String source, String defines) {
            if (type == null || language == null || source == null) {
                throw new IllegalArgumentException("Shader type, language and source are required");
            }
            this.type = type;
            this.language = language;
            this.source = source;
            this.defines = defines == null ? "" : defines;
        }
    }
    /** Program stages are copied and retained until the program is destroyed. */
    final class Descriptor {
        private final Stage[] stages;
        public Descriptor(Stage... stages) {
            if (stages == null || stages.length == 0) {
                throw new IllegalArgumentException("Shader stages are required");
            }
            this.stages = stages.clone();
            for (Stage stage : this.stages) {
                if (stage == null) {
                    throw new IllegalArgumentException("Null shader stage");
                }
            }
        }
        public Stage[] RGIStages() {
            return stages.clone();
        }
    }
}
