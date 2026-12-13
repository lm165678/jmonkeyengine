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
package com.jme3.renderer.vulkan;

import com.jme3.renderer.rgi.RGIGraphicsPipeline;
import com.jme3.renderer.rgi.RGIResource;
import com.jme3.renderer.rgi.RGIShaderProgram;
import com.jme3.renderer.rgi.pso.RGIPSOBackend;
import com.jme3.renderer.rgi.pso.RGIPSODescriptor;
import com.jme3.renderer.rgi.pso.RGIPSODescriptor.Program;
import com.jme3.renderer.rgi.pso.RGIPSODescriptor.ProgramMode;
import com.jme3.renderer.rgi.pso.RGIPSOManager;
import com.jme3.renderer.rgi.pso.RGIPSOSettings;
import com.jme3.system.AppSettings;
import java.io.IOException;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDevice;

/**
 * One device, one owner thread. A prepared program and each of its pipelines
 * are transferred once. The backend never shares a destroyable handle between
 * two independent owners, even if both request identical shader sources.
 */
final class VulkanPSOBackend implements RGIPSOBackend {
    private static final Logger LOG = Logger.getLogger(VulkanPSOBackend.class.getName());
    private final boolean captureUsage;

    private static final class Group {
        final Program source;
        final RGIShaderProgram handle;
        final Map<String, RGIGraphicsPipeline> unused = new HashMap<>();
        boolean claimed;

        Group(Program source, RGIShaderProgram handle, boolean claimed) {
            this.source = source;
            this.handle = handle;
            this.claimed = claimed;
        }
    }

    private final VulkanDrv driver;
    private final Map<String, Group> programs = new HashMap<>();
    private final Map<RGIShaderProgram, Group> owners = new IdentityHashMap<>();
    private final Map<String, Group> reserved = new HashMap<>();
    private final Map<RGIResource, RGIPSODescriptor> captured = new IdentityHashMap<>();
    // Unlink on either list eviction or renderer retirement. Neither operation
    // needs to scan the live pipelines or touch a submitted draw.
    private final Map<String, RGIResource> live = new HashMap<>();
    private final Map<RGIResource, String> transferred = new IdentityHashMap<>();
    private final boolean diagnostics;
    final RGIPSOManager manager;
    final VulkanPipelineCache cache;
    private final String startupLists;
    private Program preparing;
    private long programHits;
    private long graphicsHits;
    private long computeHits;
    private long graphicsMisses;
    private long computeMisses;
    private int warmed;

    static VulkanPSOBackend open(VulkanDrv driver, VkPhysicalDevice physical, VkDevice device, AppSettings settings) {
        try {
            RGIPSOSettings options = RGIPSOSettings.resolve(settings);
            return options.enabled() ? new VulkanPSOBackend(driver, physical, device, options) : null;
        } catch (IllegalArgumentException | SecurityException e) {
            LOG.log(Level.WARNING, "Invalid PSO configuration, using on-demand pipelines", e);
            return null;
        }
    }

    private VulkanPSOBackend(VulkanDrv driver, VkPhysicalDevice physical, VkDevice device,
            RGIPSOSettings options) {
        this.driver = driver;
        startupLists = options.preload;
        diagnostics = options.diagnostics;
        captureUsage = !options.collect.isBlank();
        manager = new RGIPSOManager(options, this);
        if (captureUsage) {
            manager.beginCollection(options.collect);
        }
        cache = new VulkanPipelineCache(physical, device, options.cacheDirectory);
    }

    @Override
    public boolean supportsCollection() {
        return captureUsage;
    }

    @Override
    public boolean isPrepared(String key) {
        Group group = reserved.get(key);
        if (group != null) {
            return !VulkanDrv.isPSORetired(group.handle);
        }
        RGIResource resource = live.get(key);
        if (resource != null && VulkanDrv.isPSORetired(resource)) {
            discard(key);
            return false;
        }
        return resource != null;
    }

    private void transfer(String key, RGIResource resource) {
        reserved.remove(key);
        live.put(key, resource);
        transferred.put(resource, key);
    }

    void loadStartupLists() {
        for (String id : startupLists.split(",")) {
            if (!id.isBlank()) {
                try {
                    manager.preloadPSOList(id.trim());
                } catch (IOException | IllegalArgumentException | SecurityException e) {
                    LOG.log(Level.WARNING, "Cannot preload PSO list " + id, e);
                }
            }
        }
    }

    Program describe(RGIShaderProgram.Descriptor shader, boolean imported, int tableCapacity) {
        if (preparing != null) {
            return preparing;
        }
        if (manager.isClosed()) {
            return null;
        }
        ProgramMode mode = tableCapacity > 0 ? ProgramMode.INDEXED
                : imported ? ProgramMode.IMPORTED : ProgramMode.EXPLICIT;
        try {
            return RGIPSODescriptor.program(shader, mode);
        } catch (IllegalArgumentException unsupported) {
            // A serialization limitation must not reject otherwise valid device input.
            LOG.log(Level.FINE, "Program cannot be persisted", unsupported);
            return null;
        }
    }

    RGIShaderProgram takeProgram(Program source) {
        if (source == null || preparing != null) {
            return null;
        }
        Group group = programs.get(source.key());
        if (group == null || group.claimed) {
            return null;
        }
        group.claimed = true;
        if (diagnostics) {
            programHits++;
        }
        if (source.isCompute()) {
            if (diagnostics) {
                computeHits++;
            }
            RGIPSODescriptor compute = RGIPSODescriptor.compute(source);
            transfer(compute.key(), group.handle);
            capture(group.handle, compute);
        }
        return group.handle;
    }

    void createdProgram(Program source, RGIShaderProgram handle) {
        if (source == null) {
            return;
        }
        Group group = new Group(source, handle, preparing == null);
        programs.put(source.key(), group);
        owners.put(handle, group);
        if (source.isCompute() && preparing == null) {
            if (diagnostics) {
                computeMisses++;
            }
            if (captureUsage) {
                capture(handle, RGIPSODescriptor.compute(source));
            }
        }
    }

    RGIPSODescriptor describe(RGIGraphicsPipeline.Descriptor graphics, boolean coverage, boolean srgb) {
        if (preparing != null || manager.isClosed()) {
            return null;
        }
        Group group = owners.get(graphics.program);
        if (group == null || (group.unused.isEmpty() && !captureUsage)) {
            return null;
        }
        try {
            return RGIPSODescriptor.graphics(group.source, graphics, coverage, srgb);
        } catch (IllegalArgumentException unsupported) {
            LOG.log(Level.FINE, "Graphics pipeline cannot be persisted", unsupported);
            return null;
        }
    }

    RGIGraphicsPipeline takeGraphics(RGIShaderProgram program, RGIPSODescriptor description) {
        if (description == null) {
            return null;
        }
        Group group = reserved.get(description.key());
        if (group == null || group.handle != program) {
            return null;
        }
        RGIGraphicsPipeline pipeline = group.unused.remove(description.key());
        transfer(description.key(), pipeline);
        if (diagnostics) {
            graphicsHits++;
        }
        capture(pipeline, description);
        return pipeline;
    }

    void createdGraphics(RGIPSODescriptor description, RGIGraphicsPipeline pipeline) {
        if (preparing == null) {
            if (diagnostics) {
                graphicsMisses++;
            }
            capture(pipeline, description);
        }
    }

    private void capture(RGIResource handle, RGIPSODescriptor description) {
        if (captureUsage && description != null && !manager.isClosed()) {
            // Keep associations even between lists. A previously built pipeline
            // may be used again without another creation callback.
            captured.put(handle, description);
            manager.record(description);
        }
    }

    void used(RGIResource handle) {
        RGIPSODescriptor description = captured.get(handle);
        if (description != null && !manager.isClosed()) {
            manager.record(description);
        }
    }

    @Override
    public void prepare(RGIPSODescriptor description) {
        driver.checkPSOPreload();
        Group group = programs.get(description.shaderKey());
        // Retirement becomes visible immediately. Native destruction (and the
        // corresponding cleanup callback) may still await GPU completion.
        if (group != null && VulkanDrv.isPSORetired(group.handle)) {
            retiring(group.handle);
            group = null;
        }
        preparing = description.program();
        try {
            if (group == null) {
                RGIShaderProgram handle;
                switch (description.mode()) {
                    case IMPORTED:
                        handle = driver.createImportedShaderProgram(description.shader());
                        break;
                    case INDEXED:
                        handle = driver.createIndexedShaderProgram(description.shader());
                        break;
                    default:
                        handle = driver.RGICreateShaderProgram(description.shader());
                }
                group = owners.get(handle);
            }
            if (!description.isCompute()) {
                RGIGraphicsPipeline pipeline = driver.createGraphicsPipeline(description.graphics(group.handle),
                        description.alphaToCoverage(), description.srgbWrite());
                group.unused.put(description.key(), pipeline);
            }
            if (description.isCompute() && group.claimed) {
                transfer(description.key(), group.handle);
            } else {
                reserved.put(description.key(), group);
            }
            warmed++;
        } catch (RuntimeException failure) {
            if (group != null) {
                discardEmpty(group);
            }
            throw new IllegalArgumentException("Unable to warm pipeline on this device", failure);
        } finally {
            preparing = null;
        }
    }

    @Override
    public void discard(String key) {
        RGIResource claimed = live.remove(key);
        if (claimed != null) {
            transferred.remove(claimed);
            return;
        }
        Group group = reserved.remove(key);
        if (group != null) {
            RGIGraphicsPipeline pipeline = group.unused.remove(key);
            if (pipeline != null) {
                driver.discardUnusedPSO(pipeline);
            }
            discardEmpty(group);
        }
    }

    private void discardEmpty(Group group) {
        if (!group.claimed && group.unused.isEmpty()) {
            owners.remove(group.handle);
            programs.remove(group.source.key(), group);
            driver.discardUnusedPSO(group.handle);
        }
    }

    void retiring(RGIResource handle) {
        captured.remove(handle);
        String key = transferred.remove(handle);
        if (key != null) {
            live.remove(key, handle);
        }
        Group group = owners.remove(handle);
        if (group != null) {
            programs.remove(group.source.key(), group);
            for (Map.Entry<String, RGIGraphicsPipeline> entry : group.unused.entrySet()) {
                reserved.remove(entry.getKey(), group);
                driver.discardUnusedPSO(entry.getValue());
            }
            group.unused.clear();
        }
    }

    @Override
    public long hitCount() {
        return graphicsHits + computeHits;
    }

    void close(boolean save) {
        try {
            if (manager.isClosed()) {
                return;
            }
            if (!save) {
                manager.cancelCollection();
            }
            if (diagnostics) {
                System.out.println("PSO_STATS nativeLoaded=" + cache.loaded() + " warmed=" + warmed
                        + " failed=" + manager.failureCount() + " programHits=" + programHits
                        + " graphicsHits=" + graphicsHits + " computeHits=" + computeHits
                        + " graphicsMisses=" + graphicsMisses + " computeMisses=" + computeMisses);
            }
            manager.close();
        } finally {
            // A closed device or manager can remain reachable after the GPU
            // handles are freed. Drop the captured shader sources with them.
            preparing = null;
            captured.clear();
            reserved.clear();
            programs.clear();
            owners.clear();
            transferred.clear();
            live.clear();
            cache.close(save);
        }
    }
}
