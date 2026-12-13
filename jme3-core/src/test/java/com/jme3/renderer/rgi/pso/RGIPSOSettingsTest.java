/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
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
package com.jme3.renderer.rgi.pso;

import com.jme3.renderer.rgi.RGIShaderProgram;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.system.AppSettings;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.prefs.Preferences;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import org.mockito.Mockito;

class RGIPSOSettingsTest {
    @TempDir
    Path root;
    private final Map<String, String> system = new HashMap<>();

    @Test
    void defaultsAreOptInAndResolutionCreatesNoFiles() {
        RGIPSOSettings defaults = resolve(new AppSettings(true), null);
        assertFalse(defaults.enabled());
        assertFalse(defaults.load);
        assertFalse(defaults.diagnostics);
        assertEquals("", defaults.collect);
        assertEquals("", defaults.preload);
        assertEquals(0, defaults.idleEntries);
        assertEquals(Path.of("PSO"), defaults.directory);
        assertEquals(root.resolve(".jme3/vulkan-pso"), defaults.cacheDirectory);
        assertFalse(Files.exists(root.resolve(".jme3")));
        assertNull(defaults.resources);
    }

    @Test
    void pureJavaConfigurationIsAnIndependentSnapshot() {
        AppSettings app = new AppSettings(true);
        app.setPsoCollection("Scenes/Test");
        app.setPsoLoadEnabled(false);
        app.setPsoPreload("");
        app.setPsoDirectory(root.resolve("ProjectData").toString());
        app.setPsoCacheDirectory("");
        app.setPsoIdleEntries(7);
        RGIPSOSettings snapshot = app.getPsoSettings();
        app.setPsoCollection("");
        app.setPsoIdleEntries(0);
        assertTrue(snapshot.enabled());
        assertFalse(snapshot.load);
        assertEquals("Scenes/Test", snapshot.collect);
        assertEquals("", snapshot.preload);
        assertEquals(root.resolve("ProjectData"), snapshot.directory);
        assertFalse(Files.exists(snapshot.directory));
        assertNull(snapshot.cacheDirectory);
        assertNull(snapshot.resources);
        assertEquals(7, snapshot.idleEntries);
        assertFalse(app.getPsoSettings().enabled());
        assertThrows(IllegalArgumentException.class, () -> app.setPsoIdleEntries(-1));
    }

    @Test
    void applicationCopiesAndMergesKeepAllPsoSettingsAndRespectExistingOverrides() {
        AppSettings source = new AppSettings(false);
        source.setPsoCollection("Capture");
        source.setPsoLoadEnabled(true);
        source.setPsoPreload("Scene");
        source.setPsoDirectory("Data");
        source.setPsoCacheDirectory("Cache");
        source.setPsoIdleEntries(9);
        source.setPsoDiagnostics(true);
        AppSettings copy = new AppSettings(true);
        copy.setPsoLoadEnabled(false);
        copy.copyFrom(source);
        AppSettings merged = new AppSettings(true);
        merged.setPsoLoadEnabled(false);
        merged.setPsoCollection("");
        merged.mergeFrom(source);
        source.clear();
        RGIPSOSettings copied = copy.getPsoSettings();
        RGIPSOSettings combined = merged.getPsoSettings();
        assertTrue(copied.load);
        assertEquals("Capture", copied.collect);
        assertFalse(combined.load);
        assertEquals("", combined.collect);
        for (RGIPSOSettings options : new RGIPSOSettings[]{copied, combined}) {
            assertEquals("Scene", options.preload);
            assertEquals(Path.of("Data"), options.directory);
            assertEquals(Path.of("Cache"), options.cacheDirectory);
            assertEquals(9, options.idleEntries);
            assertTrue(options.diagnostics);
        }
    }

    @Test
    void displayPreferencesCannotEnableCollectionOrOverrideApplicationSettings() throws Exception {
        AppSettings source = new AppSettings(false);
        source.setWidth(1280);
        source.setPsoCollection("Development");
        source.setPsoLoadEnabled(false);
        source.setPsoPreload("");
        source.setPsoDirectory("PSO");
        source.setPsoCacheDirectory("");
        source.setPsoIdleEntries(5);
        source.setPsoDiagnostics(true);
        Preferences rootNode = Mockito.mock(Preferences.class);
        Preferences profile = Mockito.mock(Preferences.class);
        Mockito.when(rootNode.node("Game")).thenReturn(profile);
        Mockito.when(profile.keys()).thenReturn(new String[]{
            "I_Width", "S_PsoCollect", "B_PsoLoad", "S_PsoPreload", "S_PsoDirectory",
            "S_PsoCacheDirectory", "I_PsoIdleEntries", "B_PsoDiagnostics"
        });
        Mockito.when(profile.getInt("I_Width", 0)).thenReturn(1920);
        // Keep this test independent of the machine's display profiles.
        try (var preferences = Mockito.mockStatic(Preferences.class)) {
            preferences.when(Preferences::userRoot).thenReturn(rootNode);
            source.save("Game");
            AppSettings saved = new AppSettings(false);
            saved.load("Game");
            assertEquals(Set.of("Width"), saved.keySet());
            source.copyFrom(saved);
            assertEquals(1920, source.getWidth());
            assertEquals("Development", source.getPsoSettings().collect);
        }
        Mockito.verify(profile).clear();
        Mockito.verify(profile).putInt("I_Width", 1280);
        Mockito.verify(profile).sync();
        Mockito.verify(profile).keys();
        Mockito.verify(profile).getInt("I_Width", 0);
        Mockito.verifyNoMoreInteractions(profile);
    }

    @Test
    void applicationOverridesSystemAndSystemOverridesProjectPerKey() throws IOException {
        system.put("jme.rgi.pso.collect", "FromJvm");
        system.put("jme.rgi.pso.load", "true");
        system.put("jme.rgi.pso.preload", "Explicit");
        system.put("jme.rgi.pso.dir", "External");
        system.put("jme.rgi.pso.cache", "DriverCache");
        system.put("jme.rgi.pso.idleEntries", "12");
        system.put("jme.rgi.pso.diagnostics", "true");
        try (URLClassLoader loader = project(root, "load=false\npreload=Project\n")) {
            Files.writeString(root.resolve(".jme-pso.dev.properties"), "collect=FromProject\n");
            RGIPSOSettings legacy = resolve(null, loader);
            assertTrue(legacy.load);
            assertTrue(legacy.diagnostics);
            assertEquals("FromJvm", legacy.collect);
            assertEquals("Explicit", legacy.preload);
            assertEquals(Path.of("External"), legacy.directory);
            assertEquals(Path.of("DriverCache"), legacy.cacheDirectory);
            assertEquals(12, legacy.idleEntries);
            assertNull(legacy.resources);

            AppSettings app = new AppSettings(false);
            app.setPsoCollection("");
            app.setPsoLoadEnabled(false);
            app.setPsoPreload("A, Scenes/B");
            app.setPsoDirectory("Custom");
            app.setPsoCacheDirectory("");
            app.setPsoIdleEntries(0);
            app.setPsoDiagnostics(false);
            RGIPSOSettings explicit = resolve(app, loader);
            assertTrue(explicit.enabled());
            assertFalse(explicit.load);
            assertEquals("", explicit.collect);
            assertEquals("A,Scenes/B", explicit.preload);
            assertEquals(Path.of("Custom"), explicit.directory);
            assertEquals(0, explicit.idleEntries);
            assertNull(explicit.cacheDirectory);
            assertNull(explicit.resources);
            assertFalse(explicit.diagnostics);
        }
    }

    @Test
    void unpackedProjectUsesOnlyItsOwnDevelopmentFileAndRequiresNoAppDefaults() throws IOException {
        Path first = root.resolve("First project");
        Path second = root.resolve("Second project");
        try (URLClassLoader a = project(first, "load=true\npreload=Global,Scenes/一\n");
                URLClassLoader b = project(second, "load=true\npreload=Global,Scenes/二\n")) {
            Files.writeString(first.resolve(".jme-pso.dev.properties"), "collect=Scene6\npreload=Ignored\n");
            Files.writeString(second.resolve("assets/.jme-pso.dev.properties"), "collect=WrongLocation\n");
            Files.writeString(second.resolve("assets/PSO/.jme-pso.dev.properties"), "collect=AlsoWrong\n");
            AppSettings app = new AppSettings(true);
            RGIPSOSettings capture = resolve(app, a);
            assertTrue(capture.load);
            assertEquals("Scene6", capture.collect);
            assertEquals("", capture.preload);
            assertEquals(first.resolve("assets/PSO"), capture.directory);
            assertNull(capture.resources);

            RGIPSOSettings other = resolve(app, b);
            assertEquals("", other.collect);
            assertEquals("Global,Scenes/二", other.preload);
            assertEquals(second.resolve("assets/PSO"), other.directory);
            assertSame(b, other.resources);
            assertFalse(app.containsKey("PsoCollect"));

            app.setPsoCollection("");
            RGIPSOSettings readOnly = resolve(app, a);
            assertEquals("Global,Scenes/一", readOnly.preload);
            assertSame(a, readOnly.resources);
        }
    }

    @Test
    void explicitFalseOrBlankListSuppressesProjectStartupWork() throws IOException {
        try (URLClassLoader loader = project(root, "load=true\npreload=Global\n")) {
            AppSettings app = new AppSettings(false);
            assertEquals("Global", resolve(app, loader).preload);
            app.setPsoLoadEnabled(false);
            assertFalse(resolve(app, loader).enabled());
            assertEquals("", resolve(app, loader).preload);
            app.setPsoLoadEnabled(true);
            app.setPsoPreload("");
            assertTrue(resolve(app, loader).enabled());
            assertEquals("", resolve(app, loader).preload);
            system.put("jme.rgi.pso.load", "false");
            assertFalse(resolve(null, loader).enabled());
        }
    }

    @Test
    void jarMetadataCanOnlySelectLoadingAndRelativeLists() throws IOException {
        Path jar = root.resolve("assets.jar");
        Files.writeString(root.resolve(".jme-pso.dev.properties"), "collect=Local\n");
        try (JarOutputStream stream = new JarOutputStream(Files.newOutputStream(jar))) {
            stream.putNextEntry(new JarEntry("PSO/project.properties"));
            stream.write(("load=true\npreload=Global,../escape,/absolute,C:/unsafe,Scenes/二\n"
                    + "collect=Forbidden\ndir=Outside\ncache=Outside\nidleEntries=12\ndiagnostics=true\n")
                    .getBytes(StandardCharsets.UTF_8));
            stream.closeEntry();
            stream.putNextEntry(new JarEntry(".jme-pso.dev.properties"));
            stream.write("collect=Embedded\n".getBytes(StandardCharsets.UTF_8));
            stream.closeEntry();
        }
        try (URLClassLoader loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, null)) {
            RGIPSOSettings packaged = resolve(null, loader);
            assertTrue(packaged.load);
            assertEquals("Global,Scenes/二", packaged.preload);
            assertEquals("", packaged.collect);
            assertEquals(Path.of("PSO"), packaged.directory);
            assertEquals(root.resolve(".jme3/vulkan-pso"), packaged.cacheDirectory);
            assertSame(loader, packaged.resources);
            assertFalse(packaged.diagnostics);
            assertEquals(0, packaged.idleEntries);
            AppSettings app = new AppSettings(false);
            app.setPsoDirectory("Portable");
            RGIPSOSettings custom = resolve(app, loader);
            assertNull(custom.resources);
            assertEquals(Path.of("Portable"), custom.directory);
        }
    }

    @Test
    void capturedListsAndObjectsCanBeLoadedDirectlyFromAReadOnlyJar() throws IOException {
        Set<String> ready = new HashSet<>();
        RGIPSOBackend backend = new RGIPSOBackend() {
            @Override
            public void prepare(RGIPSODescriptor description) {
                assertTrue(ready.add(description.key()));
            }

            @Override
            public void discard(String key) {
                assertTrue(ready.remove(key));
            }
        };
        RGIPSODescriptor compute = RGIPSODescriptor.compute(new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Compute, "GLSL430",
                        "layout(local_size_x=1) in; void main(){}", "")), RGIPSODescriptor.ProgramMode.EXPLICIT);
        Path data = root.resolve("capture");
        try (RGIPSOManager writer = new RGIPSOManager(data, backend, 0)) {
            writer.beginCollection("Scenes/Example");
            writer.record(compute);
            assertEquals(1, writer.finishCollection());
        }
        Path jar = root.resolve("project.jar");
        try (JarOutputStream stream = new JarOutputStream(Files.newOutputStream(jar))) {
            stream.putNextEntry(new JarEntry("PSO/project.properties"));
            stream.write("load=true\npreload=Scenes/Example\n".getBytes(StandardCharsets.UTF_8));
            stream.closeEntry();
            stream.putNextEntry(new JarEntry("PSO/Scenes/example.psolist"));
            Files.copy(data.resolve("Scenes/Example.psolist"), stream);
            stream.closeEntry();
            for (String name : new String[]{"Scenes/Example.psolist", "objects/" + compute.key() + ".pso"}) {
                stream.putNextEntry(new JarEntry("PSO/" + name));
                Files.copy(data.resolve(name), stream);
                stream.closeEntry();
                Files.delete(data.resolve(name));
            }
        }
        try (URLClassLoader loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, null)) {
            RGIPSOSettings options = resolve(null, loader);
            assertSame(loader, options.resources);
            try (RGIPSOManager manager = new RGIPSOManager(options, backend)) {
                assertEquals(1, manager.preloadPSOList(options.preload));
                assertEquals(Set.of(compute.key()), ready);
                assertEquals(0, manager.preloadPSOList("Scenes/example"));
                manager.releasePSOList("Scenes/example.psolist");
                assertEquals(Set.of(compute.key()), ready);
                assertThrows(IOException.class, () -> manager.preloadPSOList("Scenes/EXAMPLE"));
                assertThrows(IllegalStateException.class, () -> manager.beginCollection("Forbidden"));
                assertFalse(manager.isCollecting());
            }
        }
        assertTrue(ready.isEmpty());
    }

    @Test
    void contextLoaderSelectsTheProjectOnEachPublicResolution() throws IOException {
        Thread current = Thread.currentThread();
        ClassLoader previous = current.getContextClassLoader();
        AppSettings app = new AppSettings(false);
        app.setPsoCollection("");
        app.setPsoLoadEnabled(true);
        app.setPsoPreload("");
        try (URLClassLoader loader = project(root, "load=true\n")) {
            current.setContextClassLoader(loader);
            RGIPSOSettings resolved = RGIPSOSettings.resolve(app);
            if (System.getProperty("jme.rgi.pso.dir") == null) {
                assertSame(loader, resolved.resources);
                assertEquals(root.resolve("assets/PSO"), resolved.directory);
            } else {
                assertNull(resolved.resources);
            }
        } finally {
            current.setContextClassLoader(previous);
        }
    }

    @Test
    void escapedJavaPropertiesAndMalformedDataAreHandledWithoutPartialSelection() throws IOException {
        try (URLClassLoader loader = project(root, "")) {
            Path marker = root.resolve("assets/PSO/project.properties");
            Properties props = new Properties();
            props.setProperty("load", "true");
            props.setProperty("preload", "场景/一");
            try (OutputStream out = Files.newOutputStream(marker)) {
                props.store(out, null);
            }
            assertEquals("场景/一", resolve(null, loader).preload);
            Files.writeString(marker, "load=true\npreload=\\uXXXX\n");
            assertFalse(resolve(null, loader).enabled());
            Files.write(marker, new byte[]{(byte) 0xff});
            assertFalse(resolve(null, loader).enabled());
            Files.writeString(marker, "load=true\n#" + "a".repeat(65536));
            assertFalse(resolve(null, loader).enabled());
        }
    }

    @Test
    void invalidValuesAndInaccessibleContextCannotForceOutput() {
        ClassLoader unavailable = new ClassLoader(null) {
            @Override
            public URL getResource(String name) {
                throw new IllegalStateException("Class loader closed");
            }
        };
        system.put("jme.rgi.pso.collect", "../bad");
        system.put("jme.rgi.pso.load", "maybe");
        system.put("jme.rgi.pso.idleEntries", "-1");
        system.put("jme.rgi.pso.cache", "\0");
        RGIPSOSettings result = resolve(null, unavailable);
        assertFalse(result.enabled());
        assertNull(result.cacheDirectory);
        assertEquals(0, result.idleEntries);
        system.put("jme.rgi.pso.dir", "\0");
        system.put("jme.rgi.pso.collect", "Scene");
        system.put("jme.rgi.pso.idleEntries", "invalid");
        assertFalse(resolve(null, unavailable).enabled());
        assertEquals(0, resolve(null, unavailable).idleEntries);
    }

    private RGIPSOSettings resolve(AppSettings app, ClassLoader loader) {
        system.put("user.home", root.toString());
        return new RGIPSOSettings(app, loader, system::get);
    }

    private static URLClassLoader project(Path folder, String properties) throws IOException {
        Path assets = folder.resolve("assets");
        Path directory = Files.createDirectories(assets.resolve("PSO"));
        Files.writeString(directory.resolve("project.properties"), properties);
        return new URLClassLoader(new URL[]{assets.toUri().toURL()}, null);
    }
}
