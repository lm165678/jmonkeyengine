/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors may
 *   be used to endorse or promote products derived from this software without
 *   specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.rgi;

import com.jme3.material.RenderState;
import com.jme3.renderer.Caps;
import com.jme3.renderer.Statistics;
import com.jme3.shader.Shader;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/** CPU-only backend spy shared by facade routing tests. */
public final class RecordingRouteTestBackend implements InvocationHandler {
    public final RGILegacyBackend backend = (RGILegacyBackend) Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[]{
                RGILegacyBackend.class, RGILegacyBridge.class, RGICommandContext.class}, this);
    public final List<String> calls = new ArrayList<>();
    public final List<Object[]> arguments = new ArrayList<>();
    public final Statistics statistics = new Statistics();
    public Shader consumedShader;
    public RenderState consumedState;
    public Runnable commandContextHook;
    public String failingMethod;
    public RuntimeException failure = new IllegalStateException("Backend failure");
    public boolean nullCommandContext;

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
        String name = method.getName();
        calls.add(name);
        arguments.add(args);
        if (name.equals(failingMethod)) {
            throw failure;
        }
        if ("RGIGetCommandContext".equals(name)) {
            if (commandContextHook != null) {
                commandContextHook.run();
            }
            return nullCommandContext ? null : proxy;
        }
        if ("RGIGetCaps".equals(name)) {
            return EnumSet.of(Caps.MeshInstancing, Caps.OpenGL43);
        }
        if ("RGIGetStatistics".equals(name)) {
            return statistics;
        }
        if ("RGILegacyPipeline".equals(name)) {
            consumedShader = (Shader) args[0];
            consumedState = (RenderState) args[1];
        }
        return defaultValue(method.getReturnType());
    }

    public void clear() {
        calls.clear();
        arguments.clear();
    }

    public static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        return null;
    }
}
