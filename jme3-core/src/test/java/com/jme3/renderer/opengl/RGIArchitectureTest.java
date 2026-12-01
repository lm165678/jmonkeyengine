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
package com.jme3.renderer.opengl;

import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.renderer.rgi.RGICommandContext;
import com.jme3.renderer.rgi.RGIBuffer;
import com.jme3.renderer.rgi.RGIGraphicsPipeline;
import com.jme3.renderer.rgi.RGIPipeline;
import com.jme3.renderer.rgi.RGIRenderTarget;
import com.jme3.renderer.rgi.RGIShaderBindings;
import com.jme3.renderer.rgi.RGIShaderProgram;
import com.jme3.renderer.rgi.RGITexture;
import com.jme3.renderer.rgi.RGIVertexInput;
import com.jme3.renderer.rgi.RGIVertexLayout;
import com.jme3.material.Material;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RGIArchitectureTest {
    @Test
    void legacyRendererRetainsPublicAndProtectedApi() throws Exception {
        Set<String> actual = new HashSet<>();
        for (Method method : GLRenderer.class.getMethods()) {
            actual.add(signature(method.getModifiers(), method.getReturnType(), method.getName(),
                    method.getParameterTypes(), method.getExceptionTypes()));
        }
        for (Method method : GLRenderer.class.getDeclaredMethods()) {
            if (Modifier.isProtected(method.getModifiers())) {
                actual.add(signature(method.getModifiers(), method.getReturnType(), method.getName(),
                        method.getParameterTypes(), method.getExceptionTypes()));
            }
        }
        for (Constructor<?> constructor : GLRenderer.class.getConstructors()) {
            actual.add(signature(constructor.getModifiers(), void.class, "<init>",
                    constructor.getParameterTypes(), constructor.getExceptionTypes()));
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                getClass().getResourceAsStream("glrenderer-legacy-api.txt"), StandardCharsets.UTF_8))) {
            for (String expected : reader.lines().collect(Collectors.toList())) {
                if (!expected.isEmpty() && !expected.startsWith("#")) {
                    assertTrue(actual.contains(expected), "Lost legacy API: " + expected);
                }
            }
        }
    }

    @Test
    void commandsUseRgiPrefixAndNoOpenGlParameterTypes() {
        for (Method method : RGIInterface.class.getMethods()) {
            assertTrue(method.getName().startsWith("RGI"), method.toString());
            assertFalse(method.getReturnType().getName().startsWith("com.jme3.renderer.opengl."),
                    method.toString());
            for (Class<?> parameter : method.getParameterTypes()) {
                assertFalse(parameter.getName().startsWith("com.jme3.renderer.opengl."),
                        method.toString());
            }
        }
    }

    @Test
    void neutralCommandsAndResourceDescriptionsDoNotExposeSceneObjects() {
        Class<?>[] contracts = {
            RGIInterface.class, RGICommandContext.class, RGIBuffer.class,
            RGIGraphicsPipeline.class, RGIPipeline.class, RGIRenderTarget.class,
            RGIShaderBindings.class, RGIShaderProgram.class, RGITexture.class,
            RGIVertexInput.class, RGIVertexLayout.class
        };
        for (Class<?> contract : contracts) {
            assertNeutralContract(contract);
        }
    }

    private static void assertNeutralContract(Class<?> contract) {
        for (Method method : contract.getMethods()) {
            assertNeutralType(method.getReturnType(), method.toString());
            for (Class<?> parameter : method.getParameterTypes()) {
                assertNeutralType(parameter, method.toString());
            }
        }
        for (Constructor<?> constructor : contract.getConstructors()) {
            for (Class<?> parameter : constructor.getParameterTypes()) {
                assertNeutralType(parameter, constructor.toString());
            }
        }
        for (Field field : contract.getFields()) {
            assertNeutralType(field.getType(), field.toString());
        }
        for (Class<?> nested : contract.getDeclaredClasses()) {
            if (Modifier.isPublic(nested.getModifiers())) {
                assertNeutralContract(nested);
            }
        }
    }

    private static void assertNeutralType(Class<?> type, String member) {
        while (type.isArray()) {
            type = type.getComponentType();
        }
        assertFalse(Mesh.class.isAssignableFrom(type), member);
        assertFalse(Geometry.class.isAssignableFrom(type), member);
        assertFalse(Material.class.isAssignableFrom(type), member);
        assertFalse(type.getName().startsWith("com.jme3.renderer.opengl."), member);
    }

    @Test
    void coreNativeGlCallsStayInsideBackend() throws Exception {
        Path module = Paths.get("").toAbsolutePath();
        if (!Files.isDirectory(module.resolve("src/main/java/com/jme3"))) {
            module = module.resolve("jme3-core");
        }
        Path sources = module.resolve("src/main/java");
        assertTrue(Files.isDirectory(sources), sources.toString());
        Pattern nativeCall = Pattern.compile("\\.gl[A-Z][A-Za-z0-9_]*\\s*\\(");
        try (Stream<Path> files = Files.walk(sources)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java"))
                    .collect(Collectors.toList())) {
                String relative = sources.relativize(file).toString().replace('\\', '/');
                if (!relative.startsWith("com/jme3/renderer/opengl/")) {
                    assertFalse(nativeCall.matcher(Files.readString(file)).find(), relative);
                }
            }
        }
    }

    private static String signature(int modifiers, Class<?> result, String name,
            Class<?>[] parameters, Class<?>[] exceptions) {
        String access = Modifier.isPublic(modifiers) ? "public" : "protected";
        if (Modifier.isStatic(modifiers)) {
            access += " static";
        }
        return access + "|" + result.getTypeName() + "|" + name + "|"
                + names(parameters) + "|" + names(exceptions);
    }

    private static String names(Class<?>[] classes) {
        return Stream.of(classes).map(Class::getTypeName).collect(Collectors.joining(","));
    }
}
