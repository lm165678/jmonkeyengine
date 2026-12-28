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
package com.jme3.renderer.deferred;

import com.jme3.asset.AssetManager;
import com.jme3.renderer.Renderer;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.util.Map;

/** Owns persistent light data/programs and borrows transient GBuffer targets from FrameGraph. */
final class DeferredResources {
    static final String ROOT = "Common/MatDefs/Light/Tiled/";
    private final AssetManager assets;
    private final Renderer renderer;
    FrameBuffer gbuffer;
    Texture2D velocity;
    Texture2D giReceivers;
    Texture2D screenDiffuse;
    Texture2D screenTrace;
    private final Shader[] screenShaders = new Shader[14];
    com.jme3.renderer.framegraph.RenderTarget resolvedProbeGi;
    com.jme3.renderer.framegraph.RenderTarget fallbackProbeGi;
    com.jme3.renderer.framegraph.RenderTarget halfSdfGi;
    final Texture2D[] targets = new Texture2D[6];
    Texture2D lightTexture, tileTexture;
    BufferObject gpuIndices;
    final Mesh quad = new Quad(1, 1);
    private final Map<Integer, Shader> lightingShaders = new java.util.HashMap<>();
    static final int FAST_SDF_GI = 16;
    static final int SDF_GI_GROUP_SAMPLES = 32;
    private final Shader[] sdfGiHalfShaders = new Shader[8];
    private final Shader[] probeGiShaders = new Shader[4];
    private Shader computeShader;
    private int gpuRecords;
    private long modelVersion = -1;
    private boolean closed;

    DeferredResources(AssetManager assets, Renderer renderer) {
        this.assets = assets;
        this.renderer = renderer;
    }
    AssetManager getAssetManager() {
        return assets;
    }
    void borrowTargets(com.jme3.renderer.framegraph.RenderTarget target) {
        borrowTargets(target, target.getFrameBuffer().getNumColorTargets() == 6);
    }
    void borrowTargets(com.jme3.renderer.framegraph.RenderTarget target, boolean temporal) {
        releaseTargets();
        gbuffer = target.getFrameBuffer();
        for (int i = 0; i < 5; i++) {
            targets[i] = target.getColorTexture(i);
        }
        targets[5] = target.getDepthTexture();
        velocity = temporal ? target.getColorTexture(5) : null;
        giReceivers = gbuffer.getNumColorTargets() > 6 ? target.getColorTexture(6) : null;
    }
    Texture2D storage(Texture2D old, int width, int height, Image.Format format, int bytes) {
        requireOpen();
        if (old != null && old.getImage().getWidth() == width
            && old.getImage().getHeight() == height) {
            old.getImage().getData(0).clear();
            return old;
        }
        if (old != null) {
            old.getImage().dispose();
        }
        Texture2D texture = new Texture2D(new Image(
            format, width, height, BufferUtils.createByteBuffer(bytes), ColorSpace.Linear));
        texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        texture.setMagFilter(Texture.MagFilter.Nearest);
        return texture;
    }
    void ensureGpuIndices(int records) {
        requireOpen();
        if (gpuIndices == null || records != gpuRecords) {
            if (gpuIndices != null) {
                gpuIndices.dispose();
            }
            gpuIndices = com.jme3.renderer.framegraph.PackedBufferData.create(0);

            // std430 scalar indices use four bytes each; round allocation to 16 bytes.
            com.jme3.renderer.framegraph.PackedBufferData.set(gpuIndices, new int[((records + 3) / 4) * 4]);
            gpuRecords = records;
        }
    }
    Shader computeShader() {
        requireOpen();
        if (computeShader == null) {
            computeShader = new Shader();
            computeShader.addSource(Shader.ShaderType.Compute, ROOT + "Cull.comp",
                (String) assets.loadAsset(ROOT + "Cull.comp"), DeferredRenderContext.uniformDefines(), "GLSL430");
        }
        return computeShader;
    }
    Shader lightingShader(boolean gpu, ShadingModelRegistry models) {
        return lightingShader(gpu, models, false);
    }
    Shader lightingShader(boolean gpu, ShadingModelRegistry models, boolean probeGi) {
        return lightingShader(gpu, models, probeGi, false);
    }

    Shader lightingShader(boolean gpu, ShadingModelRegistry models, boolean probeGi, boolean halfGi) {
        return lightingShader(gpu, models, probeGi, halfGi, false, false);
    }

    Shader lightingShader(boolean gpu, ShadingModelRegistry models, boolean probeGi, boolean halfGi,
            boolean bakedShadows, boolean directLightmaps) {
        return lightingShader(gpu, models, probeGi, halfGi, bakedShadows, directLightmaps, false);
    }

    Shader lightingShader(boolean gpu, ShadingModelRegistry models, boolean probeGi, boolean halfGi,
            boolean bakedShadows, boolean directLightmaps, boolean specularOcclusion) {
        return lightingShader(gpu, models, probeGi, halfGi, bakedShadows, directLightmaps, specularOcclusion, false);
    }

    Shader lightingShader(boolean gpu, ShadingModelRegistry models, boolean probeGi, boolean halfGi,
            boolean bakedShadows, boolean directLightmaps, boolean specularOcclusion, boolean environmentSpecular) {
        return lightingShader(gpu, models, probeGi, halfGi, bakedShadows, directLightmaps,
                specularOcclusion, environmentSpecular, false, false);
    }

    Shader lightingShader(boolean gpu, ShadingModelRegistry models, boolean probeGi, boolean halfGi,
            boolean bakedShadows, boolean directLightmaps, boolean specularOcclusion, boolean environmentSpecular,
            boolean sdfGi, boolean visualizeProbes) {
        return lightingShader(gpu, models, probeGi, halfGi, bakedShadows, directLightmaps,
                specularOcclusion, environmentSpecular, sdfGi, visualizeProbes, 0);
    }

    Shader lightingShader(boolean gpu, ShadingModelRegistry models, boolean probeGi, boolean halfGi,
            boolean bakedShadows, boolean directLightmaps, boolean specularOcclusion, boolean environmentSpecular,
            boolean sdfGi, boolean visualizeProbes, int features) {
        return lightingShader(gpu, models, probeGi, halfGi, bakedShadows, directLightmaps,
                specularOcclusion, environmentSpecular, sdfGi, visualizeProbes, features, 0);
    }

    Shader lightingShader(boolean gpu, ShadingModelRegistry models, boolean probeGi, boolean halfGi,
            boolean bakedShadows, boolean directLightmaps, boolean specularOcclusion, boolean environmentSpecular,
            boolean sdfGi, boolean visualizeProbes, int features, int screenMode) {
        return lightingShader(gpu, models, probeGi, halfGi, bakedShadows, directLightmaps, specularOcclusion,
                environmentSpecular, sdfGi, visualizeProbes, features, screenMode, false);
    }

    Shader lightingShader(boolean gpu, ShadingModelRegistry models, boolean probeGi, boolean halfGi,
            boolean bakedShadows, boolean directLightmaps, boolean specularOcclusion, boolean environmentSpecular,
            boolean sdfGi, boolean visualizeProbes, int features, int screenMode, boolean tiledShadows) {
        requireOpen();
        if (modelVersion != models.getVersion()) {
            deleteLightingShaders();
            modelVersion = models.getVersion();
        }
        Map<Integer, String> customModels = models.getSources();
        int variant = screenMode * 8192 + features * 512 + (gpu ? 1 : 0) + (probeGi ? 2 : 0) + (halfGi ? 4 : 0) + (bakedShadows ? 8 : 0)
                + (directLightmaps ? 16 : 0) + (specularOcclusion ? 32 : 0) + (environmentSpecular ? 64 : 0)
                + (visualizeProbes ? 384 : sdfGi ? (halfSdfGi != null ? 256 : 128) : 0);
        if (tiledShadows) {
            variant |= Integer.MIN_VALUE;
        }
        Shader shader = lightingShaders.get(variant);
        if (shader == null) {
            String source = (String) assets.loadAsset(ROOT + "Lighting.frag");
            source = assembleLightingSource(source, customModels);
            shader = new Shader();
            String language = gpu ? "GLSL430" : "GLSL330";
            shader.addSource(Shader.ShaderType.Vertex, ROOT + "Fullscreen.vert",
                (String) assets.loadAsset(ROOT + "Fullscreen.vert"), "", language);
            shader.addSource(Shader.ShaderType.Fragment, ROOT + "Lighting.frag", source,
                DeferredRenderContext.uniformDefines() + (gpu ? "#define GPU_TILES\n" : "")
                        + (probeGi ? "#define DEFERRED_GI_LIGHT\n#define GI_PROBES\n" : "")
                        + (halfGi ? "#define DEFERRED_GI_HALF\n" : "")
                        + ((screenMode & 8) != 0 ? "#define SCREEN_CONTACT_SHADOWS\n" : "")
                        + ((screenMode & 1) != 0 ? "#define SSGI_DIFFUSE\n" : "")
                        + ((screenMode & 2) != 0 ? "#define SSGI_SPECULAR\n" : "")
                        + (features == 0 ? "" : "#define SDFGI_FEATURES " + features + "\n")
                        + (sdfGi ? "#define DEFERRED_SDF_GI\n" : "")
                        + (visualizeProbes ? "#define DEFERRED_SDF_GI_PROBES\n" : "")
                        + (sdfGi && halfSdfGi != null ? "#define DEFERRED_SDF_GI_HALF\n" : "")
                        + ((screenMode & FAST_SDF_GI) != 0 ? "#define DEFERRED_SDF_GI_FAST\n" : "")
                        + ((screenMode & SDF_GI_GROUP_SAMPLES) != 0 ? "#define SDF_GI_GROUP_SAMPLES\n" : "")
                        + (environmentSpecular ? "#define GI_ENVIRONMENT_SPECULAR\n" : "")
                        + (tiledShadows ? "#define TILE_BASED_SHADOWS\n" : "")
                        + (bakedShadows ? "#define BAKED_DIRECTIONAL_SHADOWS\n" : "")
                        + (directLightmaps ? "#define DEFERRED_BAKED_DIRECT\n" : "")
                        + (specularOcclusion ? "#define GI_SPECULAR_OCCLUSION\n"
                                + "#define GI_SPECULAR_OCCLUSION_STRENGTH\n"
                                + "#define GI_SPECULAR_OCCLUSION_LUMINANCE\n"
                                + "#define GI_SPECULAR_OCCLUSION_ROUGHNESS\n" : ""), language);
            lightingShaders.put(variant, shader);
        }
        return shader;
    }

    Shader screenShader(boolean denoise, boolean trace, boolean pyramid, boolean temporal, boolean compute) {
        requireOpen();
        int index = trace ? 2 + (pyramid ? 1 : 0) + (temporal ? 2 : 0) : (denoise ? 1 : temporal ? 6 : 0);
        if (compute) {
            index += 7;
        }
        Shader shader = screenShaders[index];
        if (shader == null) {
            shader = new Shader();
            if (!compute) {
                String vertex = ROOT + "Fullscreen.vert";
                shader.addSource(Shader.ShaderType.Vertex, vertex,
                        (String) assets.loadAsset(vertex), "", "GLSL330");
            }
            String path = ROOT + (trace ? "SsgiTrace" : "SsgiDiffuse") + (compute ? ".comp" : ".frag");
            shader.addSource(compute ? Shader.ShaderType.Compute : Shader.ShaderType.Fragment, path,
                    (String) assets.loadAsset(path), DeferredRenderContext.uniformDefines()
                            + (denoise ? "#define SSGI_FILTER\n" : "")
                            + (pyramid ? "#define SSGI_HIZ\n" : "")
                            + (temporal ? "#define SSGI_TEMPORAL\n" : ""), compute ? "GLSL430" : "GLSL330");
            screenShaders[index] = shader;
        }
        return shader;
    }

    Shader sdfGiHalfShader(int features) {
        requireOpen();
        // The half-resolution diffuse pass never traces contact shadows.
        int diffuseFeatures = features & 13;
        int variant = (features & 1) | ((features & 12) >> 1);
        Shader sdfGiHalfShader = sdfGiHalfShaders[variant];
        if (sdfGiHalfShader == null) {
            sdfGiHalfShader = new Shader();
            sdfGiHalfShader.addSource(Shader.ShaderType.Vertex, ROOT + "Fullscreen.vert",
                    (String) assets.loadAsset(ROOT + "Fullscreen.vert"), "", "GLSL330");
            String name = ROOT + "SdfGiHalf.frag";
            sdfGiHalfShader.addSource(Shader.ShaderType.Fragment, name, (String) assets.loadAsset(name),
                    DeferredRenderContext.uniformDefines()
                            + (variant == 0 ? "" : "#define SDFGI_FEATURES " + diffuseFeatures + "\n"),
                    "GLSL330");
            sdfGiHalfShaders[variant] = sdfGiHalfShader;
        }
        return sdfGiHalfShader;
    }

    Shader probeGiShader(int phase) {
        requireOpen();
        int index = phase;
        Shader shader = probeGiShaders[index];
        if (shader == null) {
            shader = new Shader();
            shader.addSource(Shader.ShaderType.Vertex, ROOT + "Fullscreen.vert",
                    (String) assets.loadAsset(ROOT + "Fullscreen.vert"), "", "GLSL330");
            String name = ROOT + (phase == 0 ? "ProbeGiHalf.frag"
                    : phase == 2 ? "ProbeGiFallback.frag" : "ProbeGiResolve.frag");
            shader.addSource(Shader.ShaderType.Fragment, name, (String) assets.loadAsset(name),
                    DeferredRenderContext.uniformDefines() + "#define GI_PROBES\n"
                            + (phase == 0 ? "#define GI_HALF_SAMPLE\n" : "")
                            + (phase == 1 ? "#define GI_FULL_FALLBACK\n" : ""), "GLSL330");
            probeGiShaders[index] = shader;
        }
        return shader;
    }
    /**
     * Generates only named function/dispatch insertion points, never edits main()
     * or embeds knowledge of built-in surface channels. Full-surface custom models
     * own their complete layout. The old per-light API uses a documented adapter.
     */
    static String assembleLightingSource(String template, Map<Integer, String> models) {
        StringBuilder functions = new StringBuilder();
        StringBuilder dispatch = new StringBuilder();
        for (Map.Entry<Integer, String> entry : models.entrySet()) {
            int id = entry.getKey();
            String source = entry.getValue();
            functions.append(source).append("\n");
            boolean fullSurface =
                java.util.regex.Pattern.compile("\\bvec4\\s+deferredSurfaceModel" + id + "\\s*\\(")
                    .matcher(source)
                    .find();
            String functionName =
                fullSurface ? "deferredSurfaceModel" + id : "shadeLegacyModel" + id;
            if (!fullSurface) {
                functions.append(legacyModelAdapter(id));
            }
            dispatch.append("    if (shadingId == ")
                .append(id)
                .append(") {\n")
                .append("        return ")
                .append(functionName)
                .append("();\n")
                .append("    }\n");
        }
        return template.replace("// CUSTOM_MODEL_FUNCTIONS", functions.toString())
            .replace("// CUSTOM_MODEL_DISPATCH", dispatch.toString());
    }

    private static String legacyModelAdapter(int id) {
        // The legacy deferredModelN API uses this per-light layout.
        // Preferred deferredSurfaceModelN functions decode their own channels.
        return "vec4 shadeLegacyModel" + id + "() {\n"
            + "    vec4 record0 = getGBuffer0();\n"
            + "    vec4 record1 = getGBuffer1();\n"
            + "    vec4 record2 = getGBuffer2();\n"
            + "    vec4 record3 = getGBuffer3();\n"
            + "    vec3 position = getWorldPosition();\n"
            + "    vec3 viewDirection = getViewDirection(position);\n"
            + "    DeferredLightList lights = getLightList();\n"
            + "    vec3 result = record3.rgb * AmbientColor;\n"
            + "    for (int entry = 0; entry < lights.count; ++entry) {\n"
            + "        DeferredLight light = getLight(lights, entry, position);\n"
            + "        result += deferredModel" + id + "(record0, record1, record2, record3,\n"
            + "                viewDirection, light.direction, light.color) * light.attenuation;\n"
            + "    }\n"
            + "    return vec4(result, record3.a);\n"
            + "}\n";
    }

    void releaseTargets() {
        // The graph releases or recycles these resources.
        gbuffer = null;
        velocity = null;
        giReceivers = null;
        screenDiffuse = null;
        screenTrace = null;
        resolvedProbeGi = null;
        fallbackProbeGi = null;
        halfSdfGi = null;
        java.util.Arrays.fill(targets, null);
    }
    private void deleteLightingShaders() {
        for (Shader shader : lightingShaders.values()) {
            if (shader != null && shader.getId() != -1) {
                shader.dispose();
            }
        }
        lightingShaders.clear();
    }
    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("Deferred resources have been released");
        }
    }

    void cleanup() {
        if (closed) {
            return;
        }
        closed = true;
        releaseTargets();
        deleteLightingShaders();
        for (Shader shader : screenShaders) {
            if (shader != null) {
                shader.dispose();
            }
        }
        for (Shader shader : sdfGiHalfShaders) {
            if (shader != null) {
                shader.dispose();
            }
        }
        java.util.Arrays.fill(sdfGiHalfShaders, null);
        for (Shader shader : probeGiShaders) {
            if (shader != null) {
                shader.dispose();
            }
        }
        java.util.Arrays.fill(probeGiShaders, null);
        if (computeShader != null && computeShader.getId() != -1) {
            computeShader.dispose();
        }
        if (lightTexture != null) {
            lightTexture.getImage().dispose();
        }
        if (tileTexture != null) {
            tileTexture.getImage().dispose();
        }
        if (gpuIndices != null) {
            gpuIndices.dispose();
        }
        for (VertexBuffer buffer : quad.getBufferList()) {
            buffer.dispose();
        }
        lightTexture = tileTexture = null;
        gpuIndices = null;
        computeShader = null;
        gpuRecords = 0;
    }
}
