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

import com.jme3.material.RenderState;
import com.jme3.material.TechniqueDef;
import com.jme3.material.logic.DefaultTechniqueDefLogic;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.*;
import com.jme3.renderer.rgi.*;
import com.jme3.renderer.rgi.pso.RGIPSOManager;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.shader.ShaderBufferBlock;
import com.jme3.shader.Uniform;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shader.bufferobject.BufferRegion;
import com.jme3.shader.bufferobject.DirtyRegionsIterator;
import com.jme3.texture.*;
import org.lwjgl.system.MemoryStack;
import java.nio.*;
import java.util.*;

/**
 * Ordinary asset import, kept separate from the explicit native command path.
 * Standard depth and managed PreShadow draws can reuse automatic bindings
 * or tracked material inputs. Shadow submissions still select the current
 * cascade, caster LOD, wind time and indirect arguments on every draw.
 * A cache miss, unsupported resource or custom logic always leaves
 * the ordinary draw available. No complete color draw is cached by opting
 * into depth input reuse. The global prepared
 * and retained geometry options remain independent. Choose the override
 * before device creation and submit on the render thread.
 * <pre>{@code
 * // 第一步：创建设备前只关闭材质输入复用，保留原有自动参数快速路径。
 * System.setProperty("jme.vulkan.reuseDepthInputs", "false");
 * // 第二步：下一次创建设备前清除覆盖，恢复默认策略。
 * System.clearProperty("jme.vulkan.reuseDepthInputs");
 * }</pre>
 * See jme3test.texture.TestDepthMaterialInputs for a runnable example.
 */
final class VulkanLegacyAdapter implements RGILegacyBackend, RGILegacyBridge, RGICommandContext {
    private static final RGIShaderBindings.StorageImageBinding[] NO_IMAGES = new RGIShaderBindings.StorageImageBinding[0];
    private final VulkanDrv device;
    private final RGIRenderer renderer;
    private final int maxAnisotropicFilter;
    private final Thread owner = Thread.currentThread();
    private final VulkanMaterialInputs.Cache retainedInputCache = new VulkanMaterialInputs.Cache();
    private final VulkanUniformLayout.Cache retainedLayoutCache = new VulkanUniformLayout.Cache();
    private final boolean retainedGeometryEnabled = Boolean.getBoolean("jme.vulkan.retainedGeometry");
    // Diagnostic A/B switch; default includes complete sequences when early caching is enabled.
    private final boolean retainedMaterialDrawsEnabled = retainedGeometryEnabled
            && Boolean.parseBoolean(System.getProperty("jme.vulkan.retainedMaterialDraws", "true"));
    private final boolean preparedDrawsEnabled = Boolean.getBoolean("jme.vulkan.preparedDraws") || retainedGeometryEnabled;
    private final boolean preparedReadOnlyBuffers = Boolean.getBoolean("jme.vulkan.preparedReadOnlyBuffers");
    private final boolean reuseDepth = Boolean.parseBoolean(System.getProperty("jme.vulkan.reuseDepth", "true"));
    private final boolean reuseDepthInputs = reuseDepth
            && Boolean.parseBoolean(System.getProperty("jme.vulkan.reuseDepthInputs", "true"));
    private long depthInputHits;
    private long depthInputCaptures;
    private long depthDraws;
    private long depthSubmissionHits;
    private long preparedBufferDraws;
    private final boolean observeVertexDependencies = Boolean.getBoolean("jme.vulkan.preparedVertexDependencies")
            || preparedDrawsEnabled;
    private final VulkanDrawCache<com.jme3.scene.Geometry, PreparedDraw> preparedDraws =
            new VulkanDrawCache<>(8192, 32L * 1024 * 1024, value -> value.charge, this::retirePreparedDraw,
                    com.jme3.scene.Geometry::getDrawBindingChanges,
                    com.jme3.scene.Geometry::getMesh, com.jme3.scene.Geometry::getMaterial, value -> value.target);
    private final ArrayList<SourceScope> sourceScopes = new ArrayList<>();
    private int sourceDepth;
    private final IdentityHashMap<VulkanParameterPool.Allocation, Integer> preparedPages = new IdentityHashMap<>();
    private long preparedPageBytes;
    private long preparedDrawHits;
    private long preparedDrawMisses;
    private long preparedSubmissionBuilds;
    private long preparedParameterReuses;
    private long retainedGeometryHits;
    private long retainedGeometryCaptures;
    private long retainedMaterialHits;
    private long retainedMaterialCaptures;
    private long retainedSequenceHits;
    private long retainedSequenceCaptures;
    private long preparedFrame;
    private int preparedSequence;
    private final Statistics statistics = new Statistics();
    private final Map<Shader, Program> programs = new IdentityHashMap<>();
    private final Map<Shader, IndexedVariant> indexedVariants = new IdentityHashMap<>();
    private final Map<Shader, IndexedVariant> indexedShaders = new IdentityHashMap<>();
    private final Map<VertexBuffer, ImportedBuffer> buffers = new IdentityHashMap<>();
    private final Map<BufferObject, ImportedBuffer> shaderBuffers = new IdentityHashMap<>();
    private final Map<VertexBuffer, ImportedBuffer> vertexAliases = new IdentityHashMap<>();
    private final Map<InputKey, ImportedInput> vertexInputs = new LinkedHashMap<>(16, .75f, true);
    private InputKey lastInputKey;
    private ImportedInput lastInput;
    private final IdentityHashMap<VertexBuffer, com.jme3.util.ChangeTracker> vertexViewChanges = new IdentityHashMap<>();
    private final Map<Image, ImportedTexture> textures = new IdentityHashMap<>();
    private final Map<FrameBuffer, ImportedTarget> targets = new IdentityHashMap<>();
    private final Map<Long, RGISampler> samplers = new HashMap<>();
    private long lastSamplerKey;
    private RGISampler lastSampler;
    private final List<RGIResource> transientResources = new ArrayList<>();
    private final Texture[][] textureUnits = new Texture[32][Texture.Type.values().length];
    private final com.jme3.texture.TextureImage[] imageUnits = new com.jme3.texture.TextureImage[32];
    private final ColorRGBA clearColor = ColorRGBA.Black.clone();
    private final ColorRGBA deferredClearColor = new ColorRGBA();
    private int deferredClear;
    private boolean preparingBindings;
    private boolean applyingDeferredClear;
    private final EnumSet<Caps> caps = EnumSet.of(Caps.FrameBuffer, Caps.FrameBufferBlit, Caps.MeshInstancing, Caps.TextureArray,
            Caps.ComputeShader, Caps.ShaderStorageBufferObject, Caps.UniformBufferObject,
            Caps.GLSL100, Caps.GLSL110, Caps.GLSL120, Caps.GLSL130, Caps.GLSL140, Caps.GLSL150,
            Caps.GLSL330, Caps.GLSL400, Caps.GLSL410, Caps.GLSL420, Caps.GLSL430);
    private FrameBuffer frameBuffer;
    private FrameBuffer mainFrameBuffer;
    private FrameBuffer defaultFrameBuffer;
    private boolean mainFrameBufferSrgb;
    private RGIRenderTarget target;
    private boolean pass;
    private boolean closed;
    private int viewportX;
    private int viewportY;
    private int viewportWidth;
    private int viewportHeight;
    private boolean clip;
    private int clipX;
    private int clipY;
    private int clipWidth;
    private int clipHeight;
    private float near;
    private float far = 1;
    private PendingPipeline pending;
    private ImportedInput input;
    private RGIShaderBindings bindings;
    private final Map<Integer, RGITexture> unboundTextures = new HashMap<>();
    private boolean linearizeSrgb;
    private boolean alphaToCoverage;
    private int defaultAnisotropicFilter = 1;

    private static class BindingState {
        VulkanParameterStaging parameterState;
        RGIShaderBindings.SampledTextureBinding[] sampledBindings;
        RGIShaderBindings.BufferBinding[] bufferBindings;
        long bindingRevision;
        RGIShaderBindings cachedBindings;
        long cachedResourceRevision;
        long cachedParameterRevision;
        VulkanParameterStaging cachedParameterStaging;
    }

    private static final class Program extends BindingState {
        IndexedVariant variant;
        int firstIndexed;
        VulkanTextureTable.Input[] indexedInputs;
        RGIShaderProgram handle;
        boolean linearizeSrgb;
        Map<String, Integer> locations;
        List<String> sampled;
        List<String> images;
        List<VulkanShaderReflection.Binding> blocks;
        boolean readOnlyBlocks;
        VulkanParameterLayout parameters;
        VulkanAutomaticUniforms automaticUniforms;
        VulkanUniformSlot[] sampledSlots;
        int[] sampledTargets;
        boolean compute;
        VulkanUniformSlot[] imageSlots;
        // Borrowed only during createShaderBindings; native bindings own their dependency snapshots.
        VulkanShaderSources sourceValidity;
        Shader.ShaderSource[] sources;
        final Map<PipelineKey, RGIGraphicsPipeline> pipelines = new HashMap<>();
        PendingPipeline lastPending;
    }

    private static final class PreparedDraw extends BindingState {
        MaterialSequence sequence;
        Texture[] sampledSources;
        VulkanSampledState[] sequenceSamples;
        long sequenceCapacity;
        MaterialInputs materialInputs;
        VulkanRetainedMaterial retainedMaterial;
        Mesh retainedMesh;
        Mesh.Mode retainedMode;
        int retainedLod;
        int retainedAnisotropy;
        boolean retainedAlphaToCoverage;
        boolean retainedTexturesValid;
        VulkanSampledDependencies retainedStorage;
        Image[] retainedImages;
        VulkanParameterStaging.AutomaticValues retainedAutomatic;
        VulkanParameterStaging.Globals sequenceGlobals;
        long retainedCapacity;
        Program program;
        FrameBuffer target;
        int ordinal;
        long charge;
        ImportedInput input;
        PendingPipeline pending;
        RGIGraphicsPipeline pipeline;
        VulkanDrv.PreparedSubmission submission;
        final RGIShaderBindings[] parameterVersions = new RGIShaderBindings[3];
        final VulkanParameterPool.Allocation[] versionPages = new VulkanParameterPool.Allocation[3];
        VulkanParameterReuse parameterReuse;
        boolean indexed;
        boolean indirect;
        int count;
        int vertices;
        int instances;
    }

    private static final class MaterialInputs {
        VulkanRetainedMaterial dependencies;
        VulkanParameterStaging.MaterialValues parameters;
        RGIShaderBindings.SampledTextureBinding[] sampled;
        Image[] images;
        Texture[] textures;
        Program program;
        int textureUnits;
        int bufferUnits;
        int anisotropy;
    }

    private static final class MaterialSequence implements AutoCloseable {
        VulkanRetainedMaterial material;
        VulkanLightingState lights;
        com.jme3.material.logic.TechniqueDrawCache.Snapshot extra;
        Shader shader;
        final ArrayList<PreparedDraw> draws = new ArrayList<>();
        // Native-resource invalidation can be published by a resource owner.
        // One sequence read replaces per-sampled-input dependency polling.
        volatile boolean valid;
        final VulkanSampledDependencies sampledDependencies = new VulkanSampledDependencies(() -> valid = false);
        boolean closed;
        boolean bindShadows;
        boolean bindGiSpecular;
        boolean bindGiEnvironmentSpecular;
        long charge;
        int shadowUnits = -1;

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            valid = false;
            sampledDependencies.close();
            if (material != null) {
                material.close();
            }
            if (lights != null) {
                lights.close();
            }
            if (extra != null) {
                extra.close();
            }
            for (PreparedDraw draw : draws) {
                if (draw.sequence == this) {
                    draw.sequence = null;
                    draw.sequenceGlobals = null;
                    if (draw.sequenceSamples != null) {
                        for (VulkanSampledState sample : draw.sequenceSamples) {
                            if (sample != null) {
                                sample.close();
                            }
                        }
                        draw.sequenceSamples = null;
                    }
                }
            }
            draws.clear();
        }
    }

    private final class SourceScope implements Renderer.GeometryScope {
        VulkanDrawCache.Group<PreparedDraw> group;
        com.jme3.scene.Geometry geometry;
        com.jme3.renderer.RenderManager manager;
        int ordinal;
        boolean depthDraw;
        boolean depthOnly;
        boolean depthInputs;
        Shader materialShader;
        MaterialInputs materialInputs;
        int materialTextureUnits = -1;
        int materialBufferUnits;
        MaterialSequence capturing;
        com.jme3.light.LightList drawLights;
        final int depth;

        SourceScope(int depth) {
            this.depth = depth;
        }

        @Override
        public void close() {
            check();
            if (sourceDepth != depth + 1 || group == null) {
                throw new IllegalStateException("Geometry source scopes must close in reverse order");
            }
            group = null;
            depthDraw = false;
            depthOnly = false;
            depthInputs = false;
            geometry = null;
            manager = null;
            materialShader = null;
            materialInputs = null;
            materialTextureUnits = -1;
            if (capturing != null) {
                capturing.close();
                capturing = null;
            }
            drawLights = null;
            sourceDepth--;
        }
    }

    @Override
    public Renderer.GeometryScope RGILegacyGeometrySource(com.jme3.scene.Geometry geometry) {
        return preparedDrawsEnabled ? openSource(geometry) : null;
    }

    private static boolean isReusableDepthTechnique(String technique) {
        return TechniqueDef.SCENE_DEPTH.equals(technique) || "PreShadow".equals(technique);
    }

    @Override
    public Renderer.GeometryScope RGILegacyGeometrySource(com.jme3.scene.Geometry geometry, String technique) {
        if (reuseDepthInputs && isReusableDepthTechnique(technique)) {
            SourceScope scope = openSource(geometry);
            scope.depthOnly = !preparedDrawsEnabled;
            return scope;
        }
        return RGILegacyGeometrySource(geometry);
    }

    private SourceScope openSource(com.jme3.scene.Geometry geometry) {
        check();
        VulkanDrawCache.Group<PreparedDraw> group = preparedDraws.source(geometry);
        if (sourceDepth == sourceScopes.size()) {
            sourceScopes.add(new SourceScope(sourceDepth));
        }
        SourceScope scope = sourceScopes.get(sourceDepth++);
        scope.group = group;
        scope.ordinal = 0;
        return scope;
    }

    private void retirePreparedDraw(PreparedDraw draw) {
        if (draw.retainedStorage != null) {
            draw.retainedStorage.close();
            draw.retainedStorage = null;
        }
        if (draw.sequence != null) {
            draw.sequence.close();
            draw.sequence = null;
        }
        if (draw.materialInputs != null) {
            draw.materialInputs.dependencies.close();
            draw.materialInputs = null;
        }
        if (draw.retainedMaterial != null) {
            draw.retainedMaterial.close();
            draw.retainedMaterial = null;
            draw.retainedMesh = null;
            draw.retainedAutomatic = null;
        }
        if (draw.input != null) {
            draw.input.release();
            draw.input = null;
        }
        retirePreparedBindings(draw);
    }

    private void retirePreparedBindings(PreparedDraw draw) {
        if (draw.parameterVersions[0] == null && draw.cachedBindings != null) {
            transientResources.add(draw.cachedBindings);
        }
        for (int i = 0; i < draw.parameterVersions.length; i++) {
            if (draw.parameterVersions[i] != null) {
                transientResources.add(draw.parameterVersions[i]);
                releasePreparedPage(draw.versionPages[i]);
                draw.parameterVersions[i] = null;
                draw.versionPages[i] = null;
            }
        }
        draw.cachedBindings = null;
    }

    private void releasePreparedPage(VulkanParameterPool.Allocation page) {
        if (page != null) {
            int count = preparedPages.get(page);
            if (count == 1) {
                preparedPages.remove(page);
                preparedPageBytes -= page.allocationBytes();
            } else {
                preparedPages.put(page, count - 1);
            }
        }
    }

    private void retainPreparedPage(VulkanParameterPool.Allocation page) {
        if (page != null) {
            Integer count = preparedPages.get(page);
            if (count == null) {
                preparedPages.put(page, 1);
                preparedPageBytes += page.allocationBytes();
            } else {
                preparedPages.put(page, count + 1);
            }
        }
    }

    static final class PipelineKey {
        final int[] state;
        final Image.Format depth;
        final VulkanAttachmentLayout attachments;
        final String layout;
        final RGIGraphicsPipeline.Topology topology;
        final int patchVertices;
        final boolean alphaToCoverage;

        PipelineKey(RenderState state, VulkanAttachmentLayout attachments, String layout,
                RGIGraphicsPipeline.Topology topology, int patchVertices, boolean alphaToCoverage) {
            // RenderState inherits identity hashCode and its equals omits some
            // disabled state. Freeze all backend fields with one value contract.
            this.state = new int[]{
                state.isWireframe() ? 1 : 0, state.getFaceCullMode().ordinal(),
                state.isDepthWrite() ? 1 : 0, state.isDepthTest() ? 1 : 0,
                state.isColorWrite() ? 1 : 0, state.getBlendEquation().ordinal(),
                state.getBlendEquationAlpha().ordinal(), state.getBlendMode().ordinal(),
                Float.floatToIntBits(state.getPolyOffsetFactor()), Float.floatToIntBits(state.getPolyOffsetUnits()),
                state.isPolyOffset() ? 1 : 0, state.isStencilTest() ? 1 : 0,
                Float.floatToIntBits(state.getLineWidth()), state.getDepthFunc().ordinal(),
                state.getFrontStencilStencilFailOperation().ordinal(), state.getFrontStencilDepthFailOperation().ordinal(),
                state.getFrontStencilDepthPassOperation().ordinal(), state.getBackStencilStencilFailOperation().ordinal(),
                state.getBackStencilDepthFailOperation().ordinal(), state.getBackStencilDepthPassOperation().ordinal(),
                state.getFrontStencilFunction().ordinal(), state.getBackStencilFunction().ordinal(),
                state.getFrontStencilMask(), state.getFrontStencilReference(),
                state.getBackStencilMask(), state.getBackStencilReference(),
                state.getCustomSfactorRGB().ordinal(), state.getCustomDfactorRGB().ordinal(),
                state.getCustomSfactorAlpha().ordinal(), state.getCustomDfactorAlpha().ordinal()
            };
            this.depth = attachments.depth;
            this.attachments = attachments;
            this.layout = layout;
            this.topology = topology;
            this.patchVertices = patchVertices;
            this.alphaToCoverage = alphaToCoverage;
        }

        boolean matchesState(RenderState current) {
            return state[0] == (current.isWireframe() ? 1 : 0)
                    && state[1] == (current.getFaceCullMode().ordinal())
                    && state[2] == (current.isDepthWrite() ? 1 : 0)
                    && state[3] == (current.isDepthTest() ? 1 : 0)
                    && state[4] == (current.isColorWrite() ? 1 : 0)
                    && state[5] == (current.getBlendEquation().ordinal())
                    && state[6] == (current.getBlendEquationAlpha().ordinal())
                    && state[7] == (current.getBlendMode().ordinal())
                    && state[8] == (Float.floatToIntBits(current.getPolyOffsetFactor()))
                    && state[9] == (Float.floatToIntBits(current.getPolyOffsetUnits()))
                    && state[10] == (current.isPolyOffset() ? 1 : 0)
                    && state[11] == (current.isStencilTest() ? 1 : 0)
                    && state[12] == (Float.floatToIntBits(current.getLineWidth()))
                    && state[13] == (current.getDepthFunc().ordinal())
                    && state[14] == (current.getFrontStencilStencilFailOperation().ordinal())
                    && state[15] == (current.getFrontStencilDepthFailOperation().ordinal())
                    && state[16] == (current.getFrontStencilDepthPassOperation().ordinal())
                    && state[17] == (current.getBackStencilStencilFailOperation().ordinal())
                    && state[18] == (current.getBackStencilDepthFailOperation().ordinal())
                    && state[19] == (current.getBackStencilDepthPassOperation().ordinal())
                    && state[20] == (current.getFrontStencilFunction().ordinal())
                    && state[21] == (current.getBackStencilFunction().ordinal())
                    && state[22] == (current.getFrontStencilMask())
                    && state[23] == (current.getFrontStencilReference())
                    && state[24] == (current.getBackStencilMask())
                    && state[25] == (current.getBackStencilReference())
                    && state[26] == (current.getCustomSfactorRGB().ordinal())
                    && state[27] == (current.getCustomDfactorRGB().ordinal())
                    && state[28] == (current.getCustomSfactorAlpha().ordinal())
                    && state[29] == (current.getCustomDfactorAlpha().ordinal());
        }

        @Override
        public int hashCode() {
            int hash = 31 * Arrays.hashCode(state) + attachments.hashCode();
            hash = 31 * hash + layout.hashCode();
            hash = 31 * hash + topology.hashCode();
            hash = 31 * hash + patchVertices;
            return 31 * hash + Boolean.hashCode(alphaToCoverage);
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof PipelineKey)) {
                return false;
            }
            PipelineKey value = (PipelineKey) other;
            return Arrays.equals(state, value.state) && attachments.equals(value.attachments) && layout.equals(value.layout)
                    && topology == value.topology && patchVertices == value.patchVertices
                    && alphaToCoverage == value.alphaToCoverage;
        }
    }

    private static final class PendingPipeline implements RGIGraphicsPipeline {
        Program program;
        Mesh.Mode sourceTopology;
        int patchVertices;
        PipelineKey fixedKey;
        String resolvedLayout;
        RGIGraphicsPipeline resolvedPipeline;
        RenderState state;
        Image.Format depth;
        VulkanAttachmentLayout attachments;
        RGIGraphicsPipeline.Topology topology;
        boolean alphaToCoverage;
    }

    private static final class ImportedTarget {
        RGIRenderTarget handle;
        int width;
        int height;
        VulkanAttachmentLayout attachments;
        VulkanAttachmentLayout storageAttachments;
        int targetIndex;
        int[] levels;
        int[] layers;
        boolean generateMipmaps;
        Image[] images;
        RGITexture[] handles;
    }

    private final class ImportedInput implements RGIVertexInput {
        RGIVertexInput handle;
        RGIVertexLayout layout;
        String signature;
        VulkanVertexSnapshot snapshot;
        final VulkanStorageWatch storage = new VulkanStorageWatch();
        private int users = 1; // Vertex-input lookup owns the initial reference.

        void retain() {
            users++;
        }

        void release() {
            if (--users == 0) {
                storage.close();
                snapshot.close();
                // Lookup eviction does not end a retained Draw's ownership.
                // Retire the native input only when both owners release it.
                transientResources.add(handle);
            }
        }
    }

    private static final class InputKey {
        final Program program;
        final VertexBuffer[] attributes;
        final VertexBuffer[] instances;
        final VertexBuffer interleaved;
        final VertexBuffer indices;

        InputKey(Program program, VertexBuffer[] attributes, VertexBuffer[] instances,
                VertexBuffer interleaved, VertexBuffer indices) {
            this.program = program;
            this.attributes = attributes;
            this.instances = instances;
            this.interleaved = interleaved;
            this.indices = indices;
        }

        @Override
        public int hashCode() {
            int hash = System.identityHashCode(program);
            hash = 31 * hash + System.identityHashCode(attributes);
            hash = 31 * hash + System.identityHashCode(instances);
            hash = 31 * hash + System.identityHashCode(interleaved);
            return 31 * hash + System.identityHashCode(indices);
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof InputKey)) {
                return false;
            }
            InputKey key = (InputKey) other;
            return program == key.program && attributes == key.attributes && instances == key.instances
                    && interleaved == key.interleaved && indices == key.indices;
        }
    }

    private static final class ImportedBuffer {
        RGIBuffer handle;
        long revision;
        int size;
        boolean retired;
        private com.jme3.util.ChangeTracker storageChanges;

        com.jme3.util.ChangeTracker storageChanges() {
            if (storageChanges == null) {
                storageChanges = new com.jme3.util.ChangeTracker();
            }
            return storageChanges;
        }

        void storageReplaced() {
            if (storageChanges != null) {
                storageChanges.invalidate();
            }
        }
    }

    private static final class ImportedTexture {
        RGITexture handle;
        VulkanTextureStorage storage = new VulkanTextureStorage();
        int samples;
        long revision;
        boolean mipmaps;
        boolean srgb;
        Texture.Type type;
    }

    VulkanLegacyAdapter(VulkanDrv device) {
        this.device = device;
        renderer = new RGIRenderer(this);
        if (device.textureTable() != null) {
            caps.add(Caps.BindlessTextures);
            caps.add(Caps.BindlessTextureIndices);
        }
        maxAnisotropicFilter = device.legacyLimits().get(Limits.TextureAnisotropy);
        if (device.supportsGeometryShaders()) {
            caps.add(Caps.GeometryShader);
        }
        if (device.supportsTessellationShaders()) {
            caps.add(Caps.TesselationShader);
        }
        if (maxAnisotropicFilter > 1) {
            caps.add(Caps.TextureFilterAnisotropic);
        }
        if (device.legacyLimits().get(Limits.FrameBufferSamples) > 1) {
            caps.add(Caps.FrameBufferMultisample);
            caps.add(Caps.TextureMultisample);
        }
        if (device.supportsBlockCompression()) {
            caps.add(Caps.TextureCompressionS3TC);
            caps.add(Caps.TextureCompressionRGTC);
            caps.add(Caps.TextureCompressionBPTC);
        }
        if (device.supportsTiming()) {
            caps.add(Caps.GpuTimerQuery);
        }
        if (device.nativeComputeQueue() != null) {
            caps.add(Caps.AsyncComputeQueue);
        }
        if (device.supportsIndirect(false)) {
            caps.add(Caps.IndirectDraw);
        }
        if (device.supportsIndirect(true)) {
            caps.add(Caps.IndirectDrawCount);
        }
        if (device.supportsFloatTextures(true, false)) {
            caps.add(Caps.HalfFloatTexture);
        }
        if (device.supportsFloatTextures(true, true)) {
            caps.add(Caps.HalfFloatTextureFilter);
        }
        if (device.supportsFloatTextures(false, false)) {
            caps.add(Caps.FloatTexture);
        }
        if (device.supportsFloatTextures(false, true)) {
            caps.add(Caps.FloatTextureFilter);
        }
        if (device.colorAttachmentLimit() > 1) {
            caps.add(Caps.FrameBufferMRT);
        }
        Image.Format[] formats = {Image.Format.R16F, Image.Format.RG16F, Image.Format.RGBA16F,
            Image.Format.R32F, Image.Format.RG32F, Image.Format.RGBA32F, Image.Format.RGB111110F};
        Caps[] support = {Caps.HalfFloatColorBufferR, Caps.HalfFloatColorBufferRG, Caps.HalfFloatColorBufferRGBA,
            Caps.FloatColorBufferR, Caps.FloatColorBufferRG, Caps.FloatColorBufferRGBA, Caps.PackedFloatColorBuffer};
        for (int i = 0; i < formats.length; i++) {
            if (device.supportsColorAttachment(formats[i])) {
                caps.add(support[i]);
            }
        }
        // Existing pipelines still query the aggregate compatibility capability.
        if (caps.contains(Caps.HalfFloatColorBufferRGBA) && caps.contains(Caps.FloatColorBufferRGBA)) {
            caps.add(Caps.FloatColorBuffer);
        }
        if (device.supportsDepthTexture(Image.Format.Depth32F)) {
            caps.add(Caps.FloatDepthBuffer);
        }
        if (device.supportsDepthTexture(Image.Format.Depth16)) {
            caps.add(Caps.DepthTexture);
        }
    }

    Renderer renderer() {
        return renderer;
    }

    long synchronizeForCapture() {
        suspend();
        device.RGIWaitResourceCommands();
        return device.nativeInstance().address();
    }

    private void check() {
        if (closed || Thread.currentThread() != owner) {
            throw new IllegalStateException("Vulkan asset adapter is closed or used from another thread");
        }
    }

    private void suspend() {
        check();
        if (deferredClear != 0 && !preparingBindings && !applyingDeferredClear) {
            begin();
        }
        if (pass) {
            device.RGIEndResourcePass();
            pass = false;
        }
    }

    /** Preserve clear ordering when callers switch from Renderer to explicit RGI. */
    void flushDeferredClear() {
        if (deferredClear != 0 && !preparingBindings && !applyingDeferredClear) {
            suspend();
        }
    }

    private void begin() {
        check();
        if (target == null) {
            throw new IllegalStateException("Select an offscreen framebuffer before drawing");
        }
        if (!pass) {
            applyingDeferredClear = true;
            try {
                device.beginImportedPass(target, deferredClear, deferredClearColor);
                pass = true;
                deferredClear = 0;
            } finally {
                applyingDeferredClear = false;
            }
        }
        if (viewportWidth > 0 && viewportHeight > 0) {
            device.viewport(viewportX, viewportY, viewportWidth, viewportHeight, near, far);
        }
        device.clipRect(clip ? clipX : 0, clip ? clipY : 0,
                clip ? clipWidth : frameBuffer.getWidth(), clip ? clipHeight : frameBuffer.getHeight());
    }

    @Override
    public void RGIInitialize() {
        check();
    }

    @Override
    public EnumSet<Caps> RGIGetCaps() {
        check();
        // Match OpenGL's renderer-owned capability set. Material queries this
        // on every draw; a defensive copy here would allocate per object.
        return caps;
    }

    @Override
    public EnumMap<Limits, Integer> RGIGetLimits() {
        check();
        return device.legacyLimits();
    }

    @Override
    public Statistics RGIGetStatistics() {
        check();
        return statistics;
    }

    @Override
    public RGIPSOManager RGIGetPSOManager() {
        check();
        return device.RGIGetPSOManager();
    }

    @Override
    public RGICommandContext RGIGetCommandContext() {
        check();
        return this;
    }

    @Override
    public void RGISetMainFrameBufferOverride(FrameBuffer value) {
        check();
        boolean usingDefault = frameBuffer == null || frameBuffer == defaultTarget();
        mainFrameBuffer = value;
        if (usingDefault) {
            RGISetFrameBuffer(null);
        }
    }

    void setDefaultFrameBuffer(FrameBuffer value) {
        check();
        FrameBuffer previous = defaultFrameBuffer;
        defaultFrameBuffer = value;
        if (frameBuffer == null || frameBuffer == previous) {
            RGISetFrameBuffer(null);
        }
    }

    private FrameBuffer defaultTarget() {
        return mainFrameBuffer == null ? defaultFrameBuffer : mainFrameBuffer;
    }

    RGIRenderTarget preparePresentationTarget(FrameBuffer source) {
        suspend();
        ImportedTarget imported = targets.get(source);
        if (imported == null) {
            throw new IllegalStateException("Presentation source has not been rendered");
        }
        return imported.handle;
    }

    @Override
    public void RGISetFrameBuffer(FrameBuffer value) {
        check();
        if (value == null) {
            value = defaultTarget();
        }
        if (value == null) {
            suspend();
            frameBuffer = null;
            target = null;
            return;
        }
        ImportedTarget entry = targets.get(value);
        if (matchesImportedTarget(value, entry)) {
            if (target != entry.handle) {
                suspend();
                RGISetViewPort(0, 0, value.getWidth(), value.getHeight());
            }
            frameBuffer = value;
            target = entry.handle;
            return;
        }
        int samples = Math.max(1, value.getSamples());
        Image.Format[] colors = new Image.Format[value.getNumColorTargets()];
        Image[] images = new Image[colors.length + 1];
        int[] levels = new int[images.length];
        int[] layers = new int[images.length];
        for (int i = 0; i < colors.length; i++) {
            colors[i] = value.getColorTarget(i).getFormat();
            images[i] = attachmentImage(value.getColorTarget(i));
        }
        images[colors.length] = value.getDepthTarget() == null ? null : attachmentImage(value.getDepthTarget());
        for (int i = 0; i < images.length; i++) {
            FrameBuffer.RenderBuffer attachment = i == colors.length ? value.getDepthTarget() : value.getColorTarget(i);
            if (attachment != null) {
                levels[i] = attachment.getLevel();
                layers[i] = attachment.getTexture() instanceof TextureCubeMap
                        ? attachment.getFace() : Math.max(0, attachment.getLayer());
            }
        }
        boolean generateMipmaps = !Boolean.FALSE.equals(value.getMipMapsGenerationHint());
        VulkanAttachmentLayout storageAttachments = new VulkanAttachmentLayout(colors, depth(value), samples);
        int targetIndex = value.getTargetIndex();
        Image.Format[] selectedColors = colors.length == 0 || targetIndex < 0
                ? colors : new Image.Format[]{colors[targetIndex]};
        boolean srgbWrite = srgbWriteEnabled(value);
        VulkanAttachmentLayout attachments = new VulkanAttachmentLayout(selectedColors, depth(value), samples, srgbWrite);
        boolean compatible = entry != null && entry.width == value.getWidth() && entry.height == value.getHeight()
                && entry.storageAttachments.equals(storageAttachments);
        RGITexture[] handles = new RGITexture[images.length];
        List<RGIResource> allocated = new ArrayList<>();
        try {
            for (int i = 0; i < handles.length; i++) {
                FrameBuffer.RenderBuffer attachment = i == colors.length ? value.getDepthTarget() : value.getColorTarget(i);
                if (attachment == null) {
                    continue;
                }
                if (images[i] != null) {
                    handles[i] = importTexture(attachment.getTexture());
                } else if (compatible && entry.images[i] == null) {
                    handles[i] = entry.handles[i];
                } else {
                    suspend();
                    if (i == 0 && supportsSrgbWriteControl(value)) {
                        handles[i] = device.createColorRenderbuffer(value.getWidth(), value.getHeight(), attachment.getFormat(), samples);
                    } else {
                        handles[i] = device.createAttachmentImage(value.getWidth(), value.getHeight(), attachment.getFormat(), samples);
                    }
                    allocated.add(handles[i]);
                }
            }
            if (!compatible || entry.attachments.srgbWrite != srgbWrite || entry.targetIndex != targetIndex
                    || entry.generateMipmaps != generateMipmaps || !Arrays.equals(entry.levels, levels) || !Arrays.equals(entry.layers, layers)
                    || !sameImages(entry.images, images) || !Arrays.equals(entry.handles, handles)) {
                suspend();
                ImportedTarget replacement = new ImportedTarget();
                // Keep all storage alive while output location zero selects one attachment.
                RGITexture[] selectedHandles = selectedColors == colors ? handles
                        : new RGITexture[]{handles[targetIndex], handles[colors.length]};
                int[] selectedLevels = selectedColors == colors ? levels : new int[]{levels[targetIndex], levels[colors.length]};
                int[] selectedLayers = selectedColors == colors ? layers : new int[]{layers[targetIndex], layers[colors.length]};
                replacement.handle = device.createRenderTarget(value.getWidth(), value.getHeight(), attachments,
                        selectedHandles, selectedLevels, selectedLayers, generateMipmaps);
                replacement.width = value.getWidth();
                replacement.height = value.getHeight();
                replacement.attachments = attachments;
                replacement.storageAttachments = storageAttachments;
                replacement.targetIndex = targetIndex;
                replacement.levels = levels;
                replacement.layers = layers;
                replacement.generateMipmaps = generateMipmaps;
                replacement.images = images;
                replacement.handles = handles;
                if (entry != null) {
                    if (entry.attachments.srgbWrite != srgbWrite) {
                        FrameBuffer changed = value;
                        preparedDraws.removeIf(draw -> draw.target == changed);
                    }
                    retireTarget(entry, handles);
                }
                entry = replacement;
                targets.put(value, entry);
            }
        } catch (RuntimeException | Error failure) {
            transientResources.addAll(allocated);
            throw failure;
        }
        if (target != entry.handle) {
            suspend();
        }
        frameBuffer = value;
        target = entry.handle;
        // Match Renderer/OpenGL: a changed or rebuilt target selects its full
        // extent, while rebinding an unchanged current target keeps its viewport.
        RGISetViewPort(0, 0, value.getWidth(), value.getHeight());
    }

    /** Reuse attachment metadata while still honoring mutable views and image storage. */
    private boolean matchesImportedTarget(FrameBuffer value, ImportedTarget entry) {
        if (entry == null || entry.width != value.getWidth() || entry.height != value.getHeight()
                || entry.attachments.srgbWrite != srgbWriteEnabled(value)
                || entry.storageAttachments.samples != Math.max(1, value.getSamples())
                || entry.targetIndex != value.getTargetIndex()
                || entry.generateMipmaps != !Boolean.FALSE.equals(value.getMipMapsGenerationHint())
                || entry.storageAttachments.colors.length != value.getNumColorTargets()
                || entry.storageAttachments.depth != depth(value)) {
            return false;
        }
        int colors = entry.storageAttachments.colors.length;
        for (int i = 0; i <= colors; i++) {
            FrameBuffer.RenderBuffer attachment = i == colors ? value.getDepthTarget() : value.getColorTarget(i);
            if (attachment == null) {
                if (entry.handles[i] != null) {
                    return false;
                }
                continue;
            }
            if (i < colors && attachment.getFormat() != entry.storageAttachments.colors[i]) {
                return false;
            }
            Image image = attachmentImage(attachment);
            int layer = attachment.getTexture() instanceof TextureCubeMap
                    ? attachment.getFace() : Math.max(0, attachment.getLayer());
            if (entry.images[i] != image || entry.levels[i] != attachment.getLevel() || entry.layers[i] != layer) {
                return false;
            }
            // Image revisions, texture types, color space and mip allocation may
            // change without replacing the FrameBuffer or its attachment objects.
            if (image != null && importTexture(attachment.getTexture()) != entry.handles[i]) {
                return false;
            }
        }
        return true;
    }

    private static Image attachmentImage(FrameBuffer.RenderBuffer attachment) {
        Texture texture = attachment.getTexture();
        if (texture != null && (texture instanceof Texture3D || attachment.getLevel() < 0
                || texture instanceof TextureCubeMap && attachment.getFace() < 0)) {
            throw new UnsupportedOperationException("Framebuffer requires a 2D mip, an array layer or an explicit cube face");
        }
        return texture == null ? null : texture.getImage();
    }

    private static boolean sameImages(Image[] first, Image[] second) {
        if (first.length != second.length) {
            return false;
        }
        for (int i = 0; i < first.length; i++) {
            if (first[i] != second[i]) {
                return false;
            }
        }
        return true;
    }

    private void retireTarget(ImportedTarget entry, RGITexture[] retained) {
        transientResources.add(entry.handle);
        for (int i = 0; i < entry.handles.length; i++) {
            if (entry.images[i] == null && entry.handles[i] != null
                    && (retained == null || !Arrays.asList(retained).contains(entry.handles[i]))) {
                transientResources.add(entry.handles[i]);
            }
        }
    }

    @Override
    public void RGIDeleteFrameBuffer(FrameBuffer value) {
        preparedDraws.removeIf(draw -> draw.target == value);
        suspend();
        ImportedTarget entry = targets.remove(value);
        if (entry != null) {
            retireTarget(entry, null);
        }
        if (frameBuffer == value) {
            frameBuffer = null;
            target = null;
        }
    }

    @Override
    public void RGICopyFrameBuffer(FrameBuffer source, FrameBuffer destination, boolean copyDepth) {
        RGICopyFrameBuffer(source, destination, true, copyDepth);
    }

    @Override
    public void RGICopyFrameBuffer(FrameBuffer source, FrameBuffer destination, boolean copyColor, boolean copyDepth) {
        suspend();
        source = source == null ? defaultTarget() : source;
        destination = destination == null ? defaultTarget() : destination;
        if (source == null || destination == null) {
            throw new UnsupportedOperationException("Vulkan offscreen copies require explicit framebuffer endpoints");
        }
        FrameBuffer previous = frameBuffer;
        int previousX = viewportX;
        int previousY = viewportY;
        int previousWidth = viewportWidth;
        int previousHeight = viewportHeight;
        try {
            RGISetFrameBuffer(source);
            RGIRenderTarget from = target;
            RGISetFrameBuffer(destination);
            device.copyTargets(from, target, copyColor, copyDepth, clip ? clipX : 0, clip ? clipY : 0,
                    clip ? clipWidth : destination.getWidth(), clip ? clipHeight : destination.getHeight());
        } finally {
            RGISetFrameBuffer(previous);
            RGISetViewPort(previousX, previousY, previousWidth, previousHeight);
        }
    }

    @Override
    public void RGIReadFrameBuffer(FrameBuffer value, ByteBuffer destination) {
        RGIReadFrameBufferWithFormat(value, destination, Image.Format.RGBA8);
    }

    private static Image.Format depth(FrameBuffer value) {
        return value.getDepthTarget() == null ? null : value.getDepthTarget().getFormat();
    }

    @Override
    public FrameBuffer RGIGetCurrentFrameBuffer() {
        check();
        return frameBuffer;
    }

    @Override
    public void RGISetViewPort(int x, int y, int width, int height) {
        check();
        viewportX = x;
        viewportY = y;
        viewportWidth = width;
        viewportHeight = height;
    }

    @Override
    public void RGIClearClipRect() {
        check();
        clip = false;
    }

    @Override
    public void RGISetClipRect(int x, int y, int width, int height) {
        check();
        clip = true;
        clipX = x;
        clipY = y;
        clipWidth = width;
        clipHeight = height;
    }

    @Override
    public void RGISetDepthRange(float start, float end) {
        check();
        if (!Float.isFinite(start) || !Float.isFinite(end)) {
            throw new IllegalArgumentException("Depth range must be finite");
        }
        near = Math.max(0, Math.min(1, start));
        far = Math.max(0, Math.min(1, end));
    }

    @Override
    public void RGISetShader(Shader shader) {
        RGILegacyShader(shader);
    }

    @Override
    public void RGIApplyRenderState(RenderState state) {
        check();
        Objects.requireNonNull(state, "render state");
        // RGIRenderer already captured this state; Vulkan applies it with the draw pipeline.
    }

    @Override
    public int RGIGetCurrentFrameBufferSamples() {
        check();
        return frameBuffer == null ? 1 : Math.max(1, frameBuffer.getSamples());
    }

    @Override
    public void RGISetAlphaToCoverage(boolean value) {
        check();
        alphaToCoverage = value;
    }

    @Override
    public boolean RGIGetAlphaToCoverage() {
        check();
        return alphaToCoverage;
    }

    @Override
    public int[] RGIGenerateProfilingTasks(int count) {
        check();
        return device.timingQueries().generate(count);
    }

    @Override
    public void RGIDeleteProfilingTasks(int... ids) {
        check();
        device.timingQueries().delete(ids);
    }

    @Override
    public void RGIStartProfiling(int id) {
        suspend();
        device.timingQueries().start(id);
    }

    @Override
    public void RGIStopProfiling() {
        suspend();
        device.timingQueries().stop();
    }

    @Override
    public boolean RGIIsProfilingActive() {
        check();
        return device.supportsTiming() && device.timingQueries().isActive();
    }

    @Override
    public boolean RGIIsTaskResultAvailable(int id) {
        check();
        return device.timingQueries().available(id);
    }

    @Override
    public long RGIGetProfilingTime(int id) {
        suspend();
        return device.timingQueries().elapsed(id);
    }

    @Override
    public void RGISetDefaultAnisotropicFilter(int level) {
        check();
        if (level < 1) {
            throw new IllegalArgumentException("Anisotropic filter level must be positive");
        }
        defaultAnisotropicFilter = level;
    }

    @Override
    public int RGIGetDefaultAnisotropicFilter() {
        check();
        return defaultAnisotropicFilter;
    }

    @Override
    public void RGISetBackgroundColor(ColorRGBA color) {
        check();
        clearColor.set(color);
    }

    @Override
    public void RGIClearBuffers(boolean color, boolean depth, boolean stencil) {
        check();
        if (target == null) {
            throw new IllegalStateException("Select an offscreen framebuffer before clearing");
        }
        boolean fullTarget = !clip || clipX <= 0 && clipY <= 0
                && (long) clipX + clipWidth >= frameBuffer.getWidth()
                && (long) clipY + clipHeight >= frameBuffer.getHeight();
        if (!pass && fullTarget) {
            // Resource preparation may need image transitions outside a pass.
            // Coalesce full-target clears until drawing or an observable boundary.
            deferredClear |= (color ? 1 : 0) | (depth ? 2 : 0) | (stencil ? 4 : 0);
            if (color) {
                deferredClearColor.set(clearColor);
            }
            return;
        }
        begin();
        device.clearAttachments(color, depth, stencil, clearColor);
    }

    @Override
    public void RGIReadFrameBufferWithFormat(FrameBuffer value, ByteBuffer destination, Image.Format format) {
        suspend();
        value = value == null ? defaultTarget() : value;
        if (value == null) {
            throw new UnsupportedOperationException("Readback requires an explicit target or main override");
        }
        RGISetFrameBuffer(value);
        ImportedTarget selected = targets.get(value);
        device.RGITransitionResource(selected.handle, RGIAccess.TRANSFER_SOURCE);
        device.readTarget(selected.handle, destination, format, viewportX, viewportY,
                viewportWidth > 0 ? viewportWidth : value.getWidth(), viewportHeight > 0 ? viewportHeight : value.getHeight());
    }

    @Override
    public void RGIPostFrame() {
        suspend();
        if (preparedDrawsEnabled || preparedDraws.size() != 0) {
            preparedDraws.trim(() -> preparedPageBytes, 32L * 1024 * 1024);
        }
        device.RGISubmitResourceCommands();
        if (!transientResources.isEmpty()) {
            device.retireImportedResources(transientResources);
            transientResources.clear();
        }
        device.collectCompletedResources();
        preparedFrame++;
    }

    @Override
    public void RGICleanup() {
        if (closed) {
            return;
        }
        suspend();
        device.RGICloseResourceCommands();
        onDeviceClosed();
    }

    void onDeviceClosed() {
        if (closed) {
            return;
        }
        preparedDraws.close();
        sourceScopes.clear();
        sourceDepth = 0;
        if (VulkanDrv.DRAW_DIAGNOSTICS && depthDraws != 0) {
            System.out.println("DEPTH_DRAWS automatic=" + depthDraws + " submissionHits=" + depthSubmissionHits);
        }
        if (VulkanDrv.DRAW_DIAGNOSTICS && depthInputCaptures != 0) {
            System.out.println("DEPTH_INPUTS captures=" + depthInputCaptures + " hits=" + depthInputHits);
        }
        if (preparedDrawsEnabled && VulkanDrv.DRAW_DIAGNOSTICS) {
            System.out.println("PREPARED_DRAWS hits=" + preparedDrawHits + " misses=" + preparedDrawMisses
                    + " submissionBuilds=" + preparedSubmissionBuilds + " parameterReuses=" + preparedParameterReuses
                    + " retainedHits=" + retainedGeometryHits + " retainedCaptures=" + retainedGeometryCaptures
                    + " materialHits=" + retainedMaterialHits + " materialCaptures=" + retainedMaterialCaptures
                    + " sequenceHits=" + retainedSequenceHits + " sequenceCaptures=" + retainedSequenceCaptures
                    + " bufferDraws=" + preparedBufferDraws);
        }
        for (IndexedVariant variant : indexedVariants.values()) {
            variant.close();
        }
        indexedVariants.clear();
        indexedShaders.clear();
        for (Program program : programs.values()) {
            program.sourceValidity.close();
        }
        programs.clear();
        buffers.clear();
        shaderBuffers.clear();
        vertexAliases.clear();
        vertexViewChanges.clear();
        for (ImportedInput cached : vertexInputs.values()) {
            cached.release();
        }
        vertexInputs.clear();
        lastInputKey = null;
        lastInput = null;
        textures.clear();
        targets.clear();
        mainFrameBuffer = null;
        defaultFrameBuffer = null;
        samplers.clear();
        lastSampler = null;
        transientResources.clear();
        for (Texture[] unit : textureUnits) {
            Arrays.fill(unit, null);
        }
        frameBuffer = null;
        target = null;
        pending = null;
        input = null;
        bindings = null;
        unboundTextures.clear();
        pass = false;
        deferredClear = 0;
        preparingBindings = false;
        applyingDeferredClear = false;
        closed = true;
    }

    @Override
    public void RGIInvalidateState() {
        suspend();
        for (Texture[] unit : textureUnits) {
            Arrays.fill(unit, null);
        }
        pending = null;
        input = null;
        bindings = null;
    }

    static final class IndexedVariant implements AutoCloseable {
        final Shader original;
        final Shader shader = new Shader();
        private final VulkanShaderSources sources;
        private final Uniform[] bound;
        private boolean invalid;
        private final Runnable invalidate = () -> invalid = true;

        static IndexedVariant create(Shader original) {
            // A mutable list may be changed without notifying the shader.
            if (original.getClass() != Shader.class || original.getBoundUniformRevision() < 0) {
                return null;
            }
            for (Shader.ShaderSource source : original.getSources()) {
                if (source.getSource().contains("bound_sampler") || source.getType() == Shader.ShaderType.Compute) {
                    return null;
                }
            }
            for (Uniform uniform : original.getBoundUniformsView()) {
                if (uniform.getClass() != Uniform.class || uniform.getBinding() == null
                        || !uniform.getName().equals("g_" + uniform.getBinding().name())) {
                    return null;
                }
            }
            return new IndexedVariant(original);
        }

        private IndexedVariant(Shader original) {
            this.original = original;
            for (Shader.ShaderSource source : original.getSources()) {
                shader.addSource(source.getType(), source.getName(), source.getSource(),
                        source.getDefines(), source.getLanguage());
            }
            bound = original.getBoundUniformsView().toArray(new Uniform[0]);
            for (Uniform uniform : bound) {
                shader.addUniformBinding(uniform.getBinding());
                uniform.getBindingChanges().addListener(invalidate);
            }
            original.getBoundUniformChanges().addListener(invalidate);
            sources = new VulkanShaderSources(original);
        }

        boolean current() {
            return !invalid && sources.matches(original);
        }

        @Override
        public void close() {
            invalid = true;
            sources.close();
            original.getBoundUniformChanges().removeListener(invalidate);
            for (Uniform uniform : bound) {
                uniform.getBindingChanges().removeListener(invalidate);
            }
        }
    }

    @Override
    public Shader RGIGetBindlessShader(Shader original) {
        check();
        VulkanTextureTable table = device.textureTable();
        // Reserve a whole material's worth of slots before choosing its variant.
        // Reuse of recorded draws is independent of free space for new entries.
        if (table == null || !caps.contains(Caps.BindlessTextureIndices)
                || !caps.contains(Caps.BindlessTextures) || table.capacity() - table.count() < textureUnits.length) {
            return original;
        }
        IndexedVariant variant = indexedVariants.get(original);
        if (variant != null && !variant.current()) {
            removeVariant(original);
            variant = null;
        }
        if (variant == null) {
            variant = IndexedVariant.create(original);
            if (variant == null) {
                return original;
            }
            indexedVariants.put(original, variant);
            indexedShaders.put(variant.shader, variant);
        }
        return variant.shader;
    }

    private void removeVariant(Shader original) {
        IndexedVariant variant = indexedVariants.remove(original);
        if (variant != null) {
            variant.close();
            indexedShaders.remove(variant.shader);
            Program compiled = programs.remove(variant.shader);
            if (compiled != null) {
                retireProgram(compiled);
            }
        }
    }

    @Override
    public int RGIGetBindlessTextureCount() {
        VulkanTextureTable table = device.textureTable();
        return table == null ? 0 : table.count();
    }

    @Override
    public void RGISetTexture(int unit, Texture texture) {
        check();
        if (unit < 0 || unit >= textureUnits.length || !(texture instanceof Texture2D)
                && !(texture instanceof TextureCubeMap) && !(texture instanceof TextureArray) && !(texture instanceof Texture3D)) {
            throw new UnsupportedOperationException("Vulkan material sampler requires a supported 2D, cube, array or 3D texture unit");
        }
        textureUnits[unit][texture.getType().ordinal()] = texture;
    }

    @Override
    public void RGISetTextureImage(int unit, com.jme3.texture.TextureImage image) {
        check();
        if (unit < 0 || unit >= imageUnits.length || image == null) {
            throw new IllegalArgumentException("Invalid image unit or view");
        }
        imageUnits[unit] = new com.jme3.texture.TextureImage(image.getTexture(), image.getLevel(), image.getLayer(), image.getAccess());
    }

    private static boolean supportsSrgbWriteControl(FrameBuffer value) {
        if (value == null || value.getNumColorTargets() != 1 || value.getColorTarget(0).getTexture() != null) {
            return false;
        }
        Image.Format format = value.getColorTarget(0).getFormat();
        return format == Image.Format.RGBA8 || format == Image.Format.RGB8;
    }

    private boolean srgbWriteEnabled(FrameBuffer value) {
        return value == defaultFrameBuffer ? mainFrameBufferSrgb : value.isSrgb() && supportsSrgbWriteControl(value);
    }

    @Override
    public void RGISetMainFrameBufferSrgb(boolean srgb) {
        check();
        if (mainFrameBufferSrgb == srgb) {
            return;
        }
        if (srgb && !supportsSrgbWriteControl(defaultFrameBuffer)) {
            throw new UnsupportedOperationException("sRGB writes require an RGB8 or RGBA8 default renderbuffer");
        }
        // A view switch changes render-pass compatibility. Preserve the
        // image, including previous draws, and retire only dependent records.
        boolean active = frameBuffer != null && frameBuffer == defaultFrameBuffer;
        if (active) {
            suspend();
        }
        mainFrameBufferSrgb = srgb;
        if (active) {
            int x = viewportX;
            int y = viewportY;
            int width = viewportWidth;
            int height = viewportHeight;
            try {
                RGISetFrameBuffer(defaultFrameBuffer);
            } catch (RuntimeException | Error failure) {
                mainFrameBufferSrgb = !srgb;
                throw failure;
            }
            RGISetViewPort(x, y, width, height);
        }
    }

    @Override
    public boolean RGIIsMainFrameBufferSrgb() {
        check();
        return mainFrameBufferSrgb;
    }

    @Override
    public void RGISetLinearizeSrgbImages(boolean linearize) {
        check();
        linearizeSrgb = linearize;
    }

    @Override
    public boolean RGIIsLinearizeSrgbImages() {
        return linearizeSrgb;
    }

    @Override
    public RGIShaderProgram RGILegacyShader(Shader shader) {
        check();
        return program(shader).handle;
    }

    List<String> computeResources(Shader shader, boolean storage) {
        check();
        Program program = program(shader);
        return storage ? program.images : program.sampled;
    }

    boolean supportsTemporalReconstruction() {
        return device.supportsTemporalReconstruction();
    }

    void clearStorageImage(Texture texture, float red, float green) {
        suspend();
        device.clearStorageImage(importTexture(texture), red, green);
    }

    private Program program(Shader shader) {
        Program existing = programs.get(shader);
        if (existing != null && existing.linearizeSrgb == linearizeSrgb && sameSources(existing, shader)) {
            return existing;
        }
        if (existing != null) {
            retireProgram(existing);
        }
        List<RGIShaderProgram.Stage> stages = new ArrayList<>();
        for (Shader.ShaderSource source : shader.getSources()) {
            // Match the existing GL uploader's renderer-owned compile definition.
            String definitions = (linearizeSrgb ? "#define SRGB 1\n" : "") + source.getDefines();
            stages.add(new RGIShaderProgram.Stage(source.getType(), source.getLanguage(), source.getSource(), definitions));
        }
        Program created = new Program();
        created.compute = shader.getSources().stream().anyMatch(source -> source.getType() == Shader.ShaderType.Compute);
        created.linearizeSrgb = linearizeSrgb;
        created.variant = indexedShaders.get(shader);
        RGIShaderProgram.Descriptor descriptor = new RGIShaderProgram.Descriptor(stages.toArray(new RGIShaderProgram.Stage[0]));
        created.handle = created.variant == null ? device.createImportedShaderProgram(descriptor)
                : device.createIndexedShaderProgram(descriptor);
        created.locations = device.vertexLocations(created.handle);
        created.sampled = device.sampledUniforms(created.handle);
        created.images = device.storageUniforms(created.handle);
        created.blocks = device.bufferBlocks(created.handle);
        created.readOnlyBlocks = true;
        for (VulkanShaderReflection.Binding block : created.blocks) {
            created.readOnlyBlocks &= !block.storageWrite;
        }
        created.parameters = device.parameters(created.handle);
        created.parameterState = new VulkanParameterStaging(created.parameters, device.usedParameters(created.handle));
        created.automaticUniforms = new VulkanAutomaticUniforms(device.usedParameters(created.handle));
        created.sampledSlots = VulkanUniformSlot.samplers(created.sampled, created.parameters);
        Map<String, VulkanTextureTable.Input> indexed = device.indexedInputs(created.handle);
        created.firstIndexed = created.sampledSlots.length - indexed.size();
        if (!indexed.isEmpty()) {
            created.indexedInputs = indexed.values().toArray(new VulkanTextureTable.Input[0]);
        }
        created.sampledTargets = new int[created.sampledSlots.length];
        for (int i = 0; i < created.sampledSlots.length; i++) {
            int view = device.sampledViewType(created.handle, created.sampledSlots[i].name);
            Texture.Type type;
            switch (view) {
                case org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_CUBE:
                    type = Texture.Type.CubeMap;
                    break;
                case org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_3D:
                    type = Texture.Type.ThreeDimensional;
                    break;
                case org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D_ARRAY:
                    type = Texture.Type.TwoDimensionalArray;
                    break;
                default:
                    type = Texture.Type.TwoDimensional;
                    break;
            }
            created.sampledTargets[i] = type.ordinal();
        }
        created.imageSlots = uniformSlots(created.images);
        created.sampledBindings = new RGIShaderBindings.SampledTextureBinding[created.sampledSlots.length];
        created.bufferBindings = new RGIShaderBindings.BufferBinding[created.blocks.size()];
        created.sources = shader.getSources().toArray(new Shader.ShaderSource[0]);
        created.sourceValidity = new VulkanShaderSources(shader);
        programs.put(shader, created);
        return created;
    }

    private static VulkanUniformSlot[] uniformSlots(Collection<String> names) {
        VulkanUniformSlot[] slots = new VulkanUniformSlot[names.size()];
        int i = 0;
        for (String name : names) {
            slots[i++] = new VulkanUniformSlot(name);
        }
        return slots;
    }

    @Override
    public List<Uniform> RGILegacyUniformBindings(Shader shader) {
        check();
        Program compiled = programs.get(shader);
        // Do not compile here or alter shared GL locations. The first draw and
        // any source/define change refresh every automatic value before import.
        if (compiled == null || compiled.linearizeSrgb != linearizeSrgb || !sameSources(compiled, shader)) {
            return shader.getBoundUniformsView();
        }
        return compiled.automaticUniforms.select(shader);
    }

    private void retireProgram(Program program) {
        program.sourceValidity.close();
        preparedDraws.removeIf(draw -> draw.program == program);
        if (lastInputKey != null && lastInputKey.program == program) {
            lastInputKey = null;
            lastInput = null;
        }
        if (program.cachedBindings != null) {
            transientResources.add(program.cachedBindings);
            program.cachedBindings = null;
        }
        Iterator<Map.Entry<InputKey, ImportedInput>> inputs = vertexInputs.entrySet().iterator();
        while (inputs.hasNext()) {
            Map.Entry<InputKey, ImportedInput> entry = inputs.next();
            if (entry.getKey().program == program) {
                entry.getValue().release();
                inputs.remove();
            }
        }
        transientResources.addAll(program.pipelines.values());
        transientResources.add(program.handle);
        if (pending != null && pending.program == program) {
            pending = null;
            bindings = null;
        }
    }

    @Override
    public void RGIDeleteShader(Shader shader) {
        suspend();
        removeVariant(shader);
        Program program = programs.remove(Objects.requireNonNull(shader, "shader"));
        if (program != null) {
            retireProgram(program);
        }
    }

    @Override
    public void RGIDeleteShaderSource(Shader.ShaderSource source) {
        suspend();
        Objects.requireNonNull(source, "shader source");
        for (Shader original : new ArrayList<>(indexedVariants.keySet())) {
            if (original.getSources().contains(source)) {
                removeVariant(original);
            }
        }
        Iterator<Program> iterator = programs.values().iterator();
        while (iterator.hasNext()) {
            Program program = iterator.next();
            for (Shader.ShaderSource imported : program.sources) {
                if (imported == source) {
                    iterator.remove();
                    retireProgram(program);
                    break;
                }
            }
        }
    }

    private static boolean sameSources(Program program, Shader shader) {
        return program.sourceValidity.matches(shader) && (program.variant == null || program.variant.current());
    }

    @Override
    public RGIGraphicsPipeline RGILegacyPipeline(Shader shader, RenderState state, Mesh.Mode topology,
            int patchVertices, FrameBuffer target) {
        check();
        if (target != frameBuffer) {
            throw new IllegalArgumentException("Material pipeline requires the selected framebuffer");
        }
        Program selected = program(shader);
        return pipeline(selected, state, topology, patchVertices, target, selected.lastPending);
    }

    private PendingPipeline pipeline(Program selected, RenderState state, Mesh.Mode topology,
            int patchVertices, FrameBuffer target, PendingPipeline cached) {
        VulkanAttachmentLayout attachments = targets.get(target).attachments;
        // Mesh has a nonzero default even on triangle/line draws.
        int controlPoints = topology == Mesh.Mode.Patch ? patchVertices : 0;
        if (cached != null && cached.sourceTopology == topology && cached.alphaToCoverage == alphaToCoverage
                && cached.patchVertices == controlPoints && cached.attachments.equals(attachments)
                && cached.fixedKey.matchesState(state)) {
            return cached;
        }
        PendingPipeline value = new PendingPipeline();
        value.sourceTopology = topology;
        value.patchVertices = controlPoints;
        switch (topology) {
            case Patch:
                value.topology = RGIGraphicsPipeline.Topology.PATCHES;
                break;
            case Points:
                value.topology = RGIGraphicsPipeline.Topology.POINTS;
                break;
            case Lines:
                value.topology = RGIGraphicsPipeline.Topology.LINES;
                break;
            case LineStrip:
                value.topology = RGIGraphicsPipeline.Topology.LINE_STRIP;
                break;
            case Triangles:
                value.topology = RGIGraphicsPipeline.Topology.TRIANGLES;
                break;
            case TriangleStrip:
                value.topology = RGIGraphicsPipeline.Topology.TRIANGLE_STRIP;
                break;
            case TriangleFan:
                value.topology = RGIGraphicsPipeline.Topology.TRIANGLE_FAN;
                break;
            default:
                throw new UnsupportedOperationException("Vulkan material topology is not implemented: " + topology);
        }
        value.program = selected;
        value.state = state.clone();
        value.alphaToCoverage = alphaToCoverage;
        value.depth = depth(target);
        value.attachments = attachments;
        value.fixedKey = new PipelineKey(value.state, attachments, "", value.topology, controlPoints, alphaToCoverage);
        selected.lastPending = value;
        return value;
    }

    @Override
    public void RGISetGraphicsPipeline(RGIGraphicsPipeline pipeline) {
        check();
        if (!(pipeline instanceof PendingPipeline)) {
            throw new IllegalArgumentException("Expected an imported material pipeline");
        }
        pending = (PendingPipeline) pipeline;
    }

    @Override
    public RGIShaderBindings RGILegacyShaderBindings(Shader shader) {
        check();
        boolean previous = preparingBindings;
        preparingBindings = true;
        try {
            return importShaderBindings(shader);
        } finally {
            preparingBindings = previous;
        }
    }

    private RGIShaderBindings importShaderBindings(Shader shader) {
        Program program = program(shader);
        return importShaderBindings(shader, program, program);
    }

    private static final Set<String> LIVE_MATERIAL_GLOBALS = Set.of(
            "g_ShadowReceive", "g_GiStaticReceiver", "g_BakedDirectDirections", "g_BakedDirectIndices",
            "g_BakedDirectLayout", "g_GiSpecularOcclusionRoughness", "g_ManagedShadows",
            "g_TiledShadowAtlasSize", "g_ShadowAtlasSize", "g_ShadowRecordCount", "g_ShadowViewRow", "g_BakedShadowAtlasSize",
            "g_GiEnvironmentSpecularCommon", "g_GiEnvironmentSpecular0", "g_GiEnvironmentSpecular1",
            "g_GiEnvironmentSpecular2", "g_GiEnvironmentSpecular3");

    // The active variant and raster state have already been selected. Only
    // skip material preparation when reflection proves there are no inputs
    // besides current world/view bindings. Keep the live mesh submission so
    // indirect command counts, instance aliases and storage hazards stay live.
    private boolean tryRenderAutomaticDepth(com.jme3.scene.Geometry geometry, RenderManager manager, Shader shader) {
        Program compiled = programs.get(shader);
        if (compiled == null || compiled.linearizeSrgb != linearizeSrgb
                || compiled.sampledSlots.length != 0 || !compiled.images.isEmpty() || !compiled.blocks.isEmpty()
                || !sameSources(compiled, shader)) {
            return false;
        }
        var active = geometry.getMaterial().getActiveTechnique();
        if (active == null || !manager.getForcedTechnique().equals(active.getDef().getName())
                || active.getDef().getLogic().getClass() != DefaultTechniqueDefLogic.class) {
            return false;
        }
        List<Uniform> automatic = compiled.automaticUniforms.select(shader);
        if (!compiled.parameterState.onlyAutomatic(shader, automatic)) {
            return false;
        }
        // renderMeshFromGeometry uses the geometry LOD. Leave a camera-selected
        // shadow LOD to the normal technique. Indirect draws select LOD on GPU.
        if ("PreShadow".equals(manager.getForcedTechnique())
                && !(geometry instanceof com.jme3.renderer.gpuscene.GpuSceneGeometry)
                && manager.getDrawLod(geometry) != geometry.getLodLevel()) {
            return false;
        }
        manager.updatePreparedUniformBindings(automatic);
        Renderer renderer = manager.getRenderer();
        renderer.prepareShader(shader);
        // The global draw cache is opt-in. Borrow its current scope if active,
        // otherwise restrict the source lifetime to this depth draw.
        try (SourceScope local = sourceDepth == 0 ? openSource(geometry) : null) {
            sourceScopes.get(sourceDepth - 1).depthDraw = true;
            DefaultTechniqueDefLogic.renderMeshFromGeometry(renderer, geometry);
        }
        return true;
    }

    @Override
    public boolean RGILegacyRetainedMaterialDraw(com.jme3.scene.Geometry geometry,
            com.jme3.light.LightList lights, RenderManager manager, Shader shader) {
        if (reuseDepth && manager.isForcedRenderStateOverridesTechnique()
                && isReusableDepthTechnique(manager.getForcedTechnique())
                && tryRenderAutomaticDepth(geometry, manager, shader)) {
            return true;
        }
        // Indirect proxies must execute their live argument/count buffer binding.
        // Only their material inputs and prepared native submission are reusable.
        if (!retainedMaterialDrawsEnabled || sourceDepth == 0
                || geometry instanceof com.jme3.renderer.gpuscene.GpuSceneGeometry) {
            return false;
        }
        check();
        SourceScope scope = sourceScopes.get(sourceDepth - 1);
        if (!scope.group.active || scope.ordinal != 0) {
            return false;
        }
        scope.geometry = geometry;
        scope.manager = manager;
        // Existing snapshots already guard source identity, technique/policy
        // revisions, mutable inputs and light identity. Reclassify eligibility
        // only on a miss, rather than doing the same work before every hit.
        for (PreparedDraw first : scope.group.recordsFor(frameBuffer)) {
            MaterialSequence sequence = first.sequence;
            if (first.ordinal != 0 || sequence == null || !sequence.valid
                    || sequence.shader != shader
                    || !sequence.material.matchesTrackedInputs(geometry, manager)
                    || !sequence.lights.matches(lights, manager)
                    || (sequence.extra != null && !sequence.extra.matches(geometry, lights, manager))) {
                continue;
            }
            if (replayMaterialSequence(sequence, geometry, manager)) {
                sequence.lights.restoreRemaining(lights);
                scope.ordinal += sequence.draws.size();
                if (VulkanDrv.DRAW_DIAGNOSTICS) {
                    retainedSequenceHits++;
                }
                return true;
            }
        }
        if (!VulkanRetainedMaterial.eligibleInputs(geometry, manager) || !VulkanLightingState.supported(lights)) {
            return false;
        }
        if (VulkanRetainedMaterial.eligible(geometry, manager)) {
            // The pre-Material fast path already owns this complete draw. Do not
            // reserve a second sequence: duplicate snapshots can evict an otherwise
            // fitting scene from the bounded cache on every frame.
            return false;
        }
        com.jme3.material.TechniqueDef definition = geometry.getMaterial().getActiveTechnique().getDef();
        Class<?> logic = definition.getLogic().getClass();
        boolean pbr = logic == com.jme3.material.logic.SinglePassAndImageBasedLightingLogic.class;
        boolean single = logic == com.jme3.material.logic.SinglePassLightingLogic.class;
        boolean multi = logic == com.jme3.material.logic.MultiPassLightingLogic.class;
        boolean statik = logic == com.jme3.material.logic.StaticPassLightingLogic.class;
        boolean standard = pbr || single || multi || statik
                || logic == com.jme3.material.logic.DefaultTechniqueDefLogic.class;
        com.jme3.material.logic.TechniqueDrawCache policy = definition.getDrawCachePolicy();
        if (!standard && policy == null) {
            return false;
        }
        MaterialSequence sequence = new MaterialSequence();
        try {
            if (policy != null) {
                sequence.extra = policy.capture(geometry, lights, manager);
                if (sequence.extra == null || sequence.extra.estimatedBytes() < 0
                        || sequence.extra.estimatedBytes() > 1024 * 1024) {
                    sequence.close();
                    return false;
                }
                sequence.charge = sequence.extra.estimatedBytes();
            }
            sequence.lights = new VulkanLightingState(lights, manager, single || multi || statik);
            sequence.charge += sequence.lights.estimatedBytes() + VulkanRetainedMaterial.estimatedBytes(geometry, manager);
            sequence.shader = shader;
            sequence.bindShadows = pbr || single || multi;
            sequence.bindGiSpecular = pbr && definition.getShaderParamDefineId("GiSpecularOcclusion") != null;
            sequence.bindGiEnvironmentSpecular = definition.getShaderParamDefineId("GiEnvironmentSpecular") != null;
            scope.capturing = sequence;
            scope.drawLights = lights;
        } catch (RuntimeException | Error failure) {
            sequence.close();
            throw failure;
        }
        return false;
    }

    @Override
    public void RGILegacyMaterialLightingPrepared(Shader shader, com.jme3.material.Material.BindUnits units) {
        if (retainedGeometryEnabled && sourceDepth > 0) {
            MaterialSequence sequence = sourceScopes.get(sourceDepth - 1).capturing;
            if (sequence != null && sequence.shader == shader) {
                sequence.shadowUnits = units.textureUnit;
            }
        }
    }

    @Override
    public void RGILegacyMaterialDrawCompleted(Shader shader) {
        if (!retainedGeometryEnabled || sourceDepth == 0) {
            return;
        }
        SourceScope scope = sourceScopes.get(sourceDepth - 1);
        MaterialSequence sequence = scope.capturing;
        scope.capturing = null;
        if (sequence == null) {
            return;
        }
        if (sequence.closed || sequence.shader != shader || sequence.draws.isEmpty()
                || sequence.draws.size() != scope.ordinal || sequence.shadowUnits < 0) {
            sequence.close();
            return;
        }
        PreparedDraw first = sequence.draws.get(0);
        if (sequence.charge > first.sequenceCapacity) {
            sequence.close();
            return;
        }
        // Capture proves that this sequence shares one structural draw state.
        // Subsequent record edits retire the sequence; only the selected state
        // needs checking on replay, not every draw in a multi-light sequence.
        Mesh mesh = scope.geometry.getMesh();
        int lod = scope.geometry.getLodLevel();
        VertexBuffer indices = mesh.getNumLodLevels() > 0 ? mesh.getLodLevel(lod)
                : mesh.getBuffer(VertexBuffer.Type.Index);
        int count = indices == null ? mesh.getVertexCount() : indices.getData().limit();
        int instances = Math.max(1, mesh.getInstanceCount());
        for (PreparedDraw draw : sequence.draws) {
            if (draw.retainedMesh != mesh || draw.program != first.program
                    || !matchesSequenceState(sequence, draw, mesh, lod, count, instances)) {
                sequence.close();
                return;
            }
        }
        try {
            sequence.material = new VulkanRetainedMaterial(scope.geometry, scope.manager, shader,
                    device.usedParameters(first.program.handle),
                    retainedInputCache, retainedLayoutCache);
            sequence.material.captureDrawInputs(scope.geometry);
            sequence.lights.captureRemaining(scope.drawLights);
            sequence.valid = true;
            if (!sequence.sampledDependencies.isCurrent()) {
                sequence.valid = false;
            }
            if (VulkanDrv.DRAW_DIAGNOSTICS) {
                retainedSequenceCaptures++;
            }
        } catch (UnsupportedOperationException unsupported) {
            sequence.close();
        }
    }

    private boolean replayMaterialSequence(MaterialSequence sequence, com.jme3.scene.Geometry geometry,
            RenderManager manager) {
        Mesh mesh = geometry.getMesh();
        int lod = geometry.getLodLevel();
        PreparedDraw first = sequence.draws.get(0);
        int instances;
        if (sequence.material.hasTrackedDrawInputs()) {
            // Mesh membership, layout and counts have already been accepted by
            // their shared mutation latch. Do not reconstruct them for replay.
            if (first.retainedAnisotropy != defaultAnisotropicFilter
                    || first.retainedAlphaToCoverage != alphaToCoverage
                    || first.program.linearizeSrgb != linearizeSrgb
                    || first.cachedBindings == null || !sameSources(first.program, sequence.shader)
                    || !first.input.storage.isCurrent()) {
                return false;
            }
            instances = first.instances;
        } else {
            VertexBuffer indices = mesh.getNumLodLevels() > 0 ? mesh.getLodLevel(lod)
                    : mesh.getBuffer(VertexBuffer.Type.Index);
            int count = indices == null ? mesh.getVertexCount() : indices.getData().limit();
            instances = Math.max(1, mesh.getInstanceCount());
            if (!matchesSequenceState(sequence, first, mesh, lod, count, instances)) {
                return false;
            }
        }
        Shader shader = sequence.shader;
        if (sequence.bindGiSpecular) {
            manager.bindGiSpecularOcclusion(shader);
        }
        if (sequence.bindShadows) {
            manager.bindManagedShadows(shader, sequence.shadowUnits);
        }
        if (sequence.bindGiEnvironmentSpecular) {
            com.jme3.environment.gi.GiEnvironmentSpecular.bind(shader, geometry, manager);
        }
        ImportedTarget activeTarget = targets.get(frameBuffer);
        for (PreparedDraw draw : sequence.draws) {
            for (int i = 0; i < draw.sequenceSamples.length; i++) {
                VulkanSampledState sample = draw.sequenceSamples[i];
                VulkanUniformSlot slot = draw.program.sampledSlots[i];
                if (sequence.bindShadows && slot instanceof VulkanUniformSlot.ManagedShadow) {
                    Texture current = sampledTexture(draw.program, i, slot.textureUnit(shader));
                    // View-owned shadow images change independently of Material.
                    // Import performs uploads/layout transitions before any draw;
                    // only the descriptor dependency changes when storage changes.
                    RGITexture live = current == null ? unboundTexture(draw.program, slot.name) : texture(current);
                    RGISampler sampling = sampler(current);
                    RGIShaderBindings.SampledTextureBinding previous = draw.sampledBindings[i];
                    if (previous.texture != live || previous.sampler != sampling) {
                        draw.sampledBindings[i] = new RGIShaderBindings.SampledTextureBinding(
                                slot.name, live, sampling);
                        draw.bindingRevision++;
                    }
                    draw.sampledSources[i] = current;
                    if (sample.texture != current || sample.image != (current == null ? null : current.getImage())) {
                        sample.close();
                        draw.sequenceSamples[i] = new VulkanSampledState(current, false);
                    }
                } else if (sample != null && !sample.matches()) {
                    return false;
                }
                RGITexture handle = draw.sampledBindings[i].texture;
                if (!device.isSampledTextureReady(handle, true)) {
                    return false;
                }
                if (activeTarget != null) {
                    for (RGITexture attachment : activeTarget.handles) {
                        if (attachment == handle) {
                            return false;
                        }
                    }
                }
            }
        }
        // Importing a live shadow can replace storage shared with a stable
        // binding in this sequence. Detect that before replaying any prefix.
        if (sequence.bindShadows && !sequence.valid) {
            return false;
        }
        for (PreparedDraw draw : sequence.draws) {
            manager.updatePreparedUniformBindings(draw.retainedAutomatic.bindings);
            VulkanParameterStaging staging = draw.parameterState;
            staging.updateAutomatic(draw.retainedAutomatic);
            staging.updateGlobals(shader, draw.sequenceGlobals);
            bindings = draw.cachedBindings;
            if (draw.cachedResourceRevision != draw.bindingRevision
                    || draw.cachedParameterStaging != staging || draw.cachedParameterRevision != staging.revision()) {
                bindings = importPreparedBindings(draw, draw.program, staging, draw.bufferBindings,
                        draw.sampledBindings, NO_IMAGES, staging.revision());
            }
            pending = draw.pending;
            input = draw.input;
            begin();
            device.drawPrepared(draw.submission, bindings, draw.count, draw.instances);
            statistics.onMeshDrawn(mesh, lod, instances);
        }
        return true;
    }

    private boolean matchesSequenceState(MaterialSequence sequence, PreparedDraw draw, Mesh mesh,
            int lod, int count, int instances) {
        return draw.sequence == sequence && draw.target == frameBuffer
                && draw.retainedMode == mesh.getMode() && draw.retainedLod == lod && mesh.getLineWidth() == 1
                && (draw.retainedMode != Mesh.Mode.Patch || draw.pending.patchVertices == mesh.getPatchVertexCount())
                && draw.retainedAnisotropy == defaultAnisotropicFilter
                && draw.retainedAlphaToCoverage == alphaToCoverage
                && draw.program.linearizeSrgb == linearizeSrgb && draw.cachedBindings != null
                && draw.count == count && draw.instances == instances && sameSources(draw.program, sequence.shader)
                && draw.input.storage.isCurrent();
    }

    private void captureSequenceDraw(SourceScope scope, PreparedDraw draw, Shader shader, Mesh mesh, int lod) {
        MaterialSequence sequence = scope.capturing;
        if (sequence == null || sequence.closed || sequence.shader != shader || draw.sequenceCapacity == 0) {
            return;
        }
        draw.parameterState.captureFrom(draw.cachedParameterStaging);
        draw.sequenceGlobals = draw.parameterState.selectGlobals(LIVE_MATERIAL_GLOBALS);
        draw.retainedMesh = mesh;
        draw.retainedMode = mesh.getMode();
        draw.retainedLod = lod;
        draw.retainedAnisotropy = defaultAnisotropicFilter;
        draw.retainedAlphaToCoverage = alphaToCoverage;
        draw.retainedAutomatic = draw.parameterState.createAutomaticValues(shader);
        draw.sequenceSamples = new VulkanSampledState[draw.sampledSources.length];
        draw.sequence = sequence;
        sequence.draws.add(draw);
        for (int i = 0; i < draw.sampledSources.length; i++) {
            boolean liveShadow = sequence.bindShadows
                    && draw.program.sampledSlots[i] instanceof VulkanUniformSlot.ManagedShadow;
            if (liveShadow || !sequence.sampledDependencies.add(draw.sampledSources[i])) {
                draw.sequenceSamples[i] = new VulkanSampledState(draw.sampledSources[i], !liveShadow);
            }
            // Live shadows are imported above on every replay. All other native
            // replacements invalidate the sequence before its existing valid check.
            if (!liveShadow && !watchTextureStorage(sequence.sampledDependencies,
                    draw.sampledSources[i] == null ? null : draw.sampledSources[i].getImage(),
                    draw.sampledBindings[i].texture)) {
                sequence.close();
                return;
            }
        }
    }

    @Override
    public boolean RGILegacyRetainedMaterial(com.jme3.scene.Geometry geometry,
            com.jme3.renderer.RenderManager manager, Shader shader, com.jme3.material.Material.BindUnits units) {
        if (sourceDepth == 0) {
            return false;
        }
        check();
        SourceScope scope = sourceScopes.get(sourceDepth - 1);
        boolean depth = reuseDepthInputs && manager.isForcedRenderStateOverridesTechnique()
                && isReusableDepthTechnique(manager.getForcedTechnique());
        if (!retainedGeometryEnabled && !depth) {
            return false;
        }
        scope.materialInputs = null;
        scope.materialShader = null;
        scope.materialTextureUnits = -1;
        if (!scope.group.active || scope.ordinal != 0 || !VulkanRetainedMaterial.eligibleInputs(geometry, manager)) {
            return false;
        }
        Class<?> logic = geometry.getMaterial().getActiveTechnique().getDef().getLogic().getClass();
        if (depth && logic == DefaultTechniqueDefLogic.class) {
            // Only reuse the material bytes and sampled bindings. The active
            // render state, globals, mesh and indirect arguments remain live.
            Program program = programs.get(shader);
            scope.depthInputs = program == null || (program.blocks.isEmpty() && program.images.isEmpty());
        }
        if (!scope.depthInputs && !retainedGeometryEnabled) {
            return false;
        }
        if (logic != com.jme3.material.logic.DefaultTechniqueDefLogic.class
                && logic != com.jme3.material.logic.SinglePassLightingLogic.class
                && logic != com.jme3.material.logic.SinglePassAndImageBasedLightingLogic.class
                && logic != com.jme3.material.logic.MultiPassLightingLogic.class
                && logic != com.jme3.material.logic.StaticPassLightingLogic.class) {
            // A custom callback can transform m_ uniforms. Its complete sequence
            // is captured separately; fallback must supply the original inputs.
            return false;
        }
        scope.geometry = geometry;
        scope.manager = manager;
        scope.materialShader = shader;
        for (PreparedDraw draw : scope.group.recordsFor(frameBuffer)) {
            MaterialInputs saved = draw.materialInputs;
            if (saved == null || saved.dependencies.shader != shader
                    || saved.program.linearizeSrgb != linearizeSrgb || saved.anisotropy != defaultAnisotropicFilter
                    || !saved.dependencies.matchesTrackedInputs(geometry, manager) || !sameSources(saved.program, shader)) {
                continue;
            }
            boolean ready = true;
            ImportedTarget activeTarget = targets.get(frameBuffer);
            for (int i = 0; i < saved.sampled.length; i++) {
                RGIShaderBindings.SampledTextureBinding sample = saved.sampled[i];
                if (sample == null) {
                    continue;
                }
                ImportedTexture imported = textures.get(saved.images[i]);
                if (imported == null || imported.handle != sample.texture
                        || !device.isSampledTextureReady(sample.texture, true)) {
                    ready = false;
                    break;
                }
                if (activeTarget != null) {
                    for (RGITexture attachment : activeTarget.handles) {
                        if (attachment == sample.texture) {
                            ready = false;
                            break;
                        }
                    }
                }
            }
            if (ready) {
                scope.materialInputs = saved;
                units.textureUnit = saved.textureUnits;
                units.bufferUnit = saved.bufferUnits;
                if (VulkanDrv.DRAW_DIAGNOSTICS) {
                    retainedMaterialHits++;
                    if (scope.depthInputs) {
                        depthInputHits++;
                    }
                }
                return true;
            }
        }
        return false;
    }

    @Override
    public void RGILegacyMaterialInputsPrepared(Shader shader, com.jme3.material.Material.BindUnits units) {
        if (sourceDepth > 0) {
            SourceScope scope = sourceScopes.get(sourceDepth - 1);
            if (scope.materialShader == shader) {
                scope.materialTextureUnits = units.textureUnit;
                scope.materialBufferUnits = units.bufferUnit;
            }
        }
    }

    private void captureMaterialInputs(SourceScope scope, PreparedDraw draw, Shader shader) {
        if (scope.materialInputs != null || scope.materialShader != shader || scope.materialTextureUnits < 0
                || draw.ordinal != 0 || scope.materialBufferUnits != 0 || draw.retainedCapacity == 0
                || VulkanRetainedMaterial.estimatedBytes(scope.geometry, scope.manager) > draw.retainedCapacity) {
            return;
        }
        MaterialInputs saved = new MaterialInputs();
        saved.program = draw.program;
        saved.sampled = new RGIShaderBindings.SampledTextureBinding[draw.program.sampledSlots.length];
        saved.images = new Image[saved.sampled.length];
        saved.textures = new Texture[saved.sampled.length];
        for (int i = 0; i < saved.sampled.length; i++) {
            VulkanUniformSlot slot = draw.program.sampledSlots[i];
            if (!slot.name.startsWith("m_")) {
                continue;
            }
            Object value = slot.get(shader).getValue();
            int unit = value instanceof Integer ? (Integer) value : -1;
            Texture texture = unit >= 0 && unit < scope.materialTextureUnits ? sampledTexture(draw.program, i, unit) : null;
            if (texture == null || texture.getImage() == null) {
                return;
            }
            saved.sampled[i] = draw.sampledBindings[i];
            saved.images[i] = texture.getImage();
            saved.textures[i] = texture;
        }
        try {
            saved.dependencies = new VulkanRetainedMaterial(scope.geometry, scope.manager, shader,
                    device.usedParameters(draw.program.handle),
                    retainedInputCache, retainedLayoutCache, !scope.depthInputs);
        } catch (UnsupportedOperationException unsupported) {
            return;
        }
        // Capture m_ bytes before later objects overwrite the shared Shader.
        draw.parameterState.update(shader);
        saved.parameters = new VulkanParameterStaging.MaterialValues(draw.parameterState);
        saved.textureUnits = scope.materialTextureUnits;
        saved.bufferUnits = scope.materialBufferUnits;
        saved.anisotropy = defaultAnisotropicFilter;
        if (draw.materialInputs != null) {
            draw.materialInputs.dependencies.close();
        }
        draw.materialInputs = saved;
        if (VulkanDrv.DRAW_DIAGNOSTICS) {
            retainedMaterialCaptures++;
            if (scope.depthInputs) {
                depthInputCaptures++;
            }
        }
    }

    @Override
    public boolean RGILegacyRetainedGeometry(com.jme3.scene.Geometry geometry,
            com.jme3.renderer.RenderManager manager) {
        if (!retainedGeometryEnabled || sourceDepth == 0) {
            return false;
        }
        check();
        SourceScope scope = sourceScopes.get(sourceDepth - 1);
        // Borrow only for this scope. Cache values must not strongly retain the
        // Geometry used as their weak key, including through callback closures.
        scope.geometry = geometry;
        scope.manager = manager;
        if (!VulkanRetainedMaterial.trackedGeometry(geometry) || scope.ordinal != 0 || !scope.group.active) {
            return false;
        }
        Mesh mesh = geometry.getMesh();
        if (mesh.getVertexCount() == 0 || mesh.getTriangleCount() == 0) {
            return false;
        }
        List<PreparedDraw> candidates = scope.group.recordsFor(frameBuffer);
        for (int recordIndex = 0; recordIndex < candidates.size(); recordIndex++) {
            PreparedDraw draw = candidates.get(recordIndex);
            VulkanRetainedMaterial material = draw.retainedMaterial;
            if (material == null || draw.ordinal != 0
                    || (!material.hasTrackedDrawInputs() && (draw.retainedMode != mesh.getMode()
                    || draw.retainedMode == Mesh.Mode.Patch && draw.pending.patchVertices != mesh.getPatchVertexCount()
                    || draw.retainedLod != geometry.getLodLevel() || mesh.getLineWidth() != 1))
                    || draw.retainedAnisotropy != defaultAnisotropicFilter
                    || draw.retainedAlphaToCoverage != alphaToCoverage
                    || !draw.retainedTexturesValid
                    || draw.program.linearizeSrgb != linearizeSrgb || draw.cachedBindings == null
                    // This record only captures default logic with no view-selected
                    // defines. Equal complete inputs may survive repeated setters.
                    || !material.matchesTrackedInputs(geometry, manager) || !sameSources(draw.program, material.shader)) {
                continue;
            }
            if (!draw.input.storage.isCurrent()) {
                continue;
            }
            boolean sampledReady = true;
            boolean needsTransition = false;
            ImportedTarget activeTarget = targets.get(frameBuffer);
            for (RGIShaderBindings.SampledTextureBinding sample : draw.sampledBindings) {
                if (activeTarget != null) {
                    for (RGITexture attachment : activeTarget.handles) {
                        if (attachment == sample.texture) {
                            sampledReady = false;
                            break;
                        }
                    }
                }
                needsTransition |= !device.isSampledTextureReady(sample.texture, false);
            }
            if (!sampledReady) {
                continue;
            }
            // GPU writes do not replace the draw's bindings. Prepare their
            // dependencies before drawing, without consuming the pending clear.
            boolean previousPreparing = preparingBindings;
            preparingBindings = true;
            try {
                for (int i = 0; i < draw.sampledBindings.length; i++) {
                    RGITexture texture = draw.sampledBindings[i].texture;
                    boolean mipmaps = draw.sampledSources[i].getMinFilter().usesMipMapLevels();
                    if (needsTransition || !device.isSampledTextureReady(texture, mipmaps)) {
                        suspend();
                        device.prepareSampledTexture(texture, mipmaps);
                    }
                }
            } finally {
                preparingBindings = previousPreparing;
            }
            manager.updatePreparedUniformBindings(draw.retainedAutomatic.bindings);
            VulkanParameterStaging staging = draw.parameterState;
            staging.updateAutomatic(draw.retainedAutomatic);
            bindings = draw.cachedBindings;
            if (draw.cachedParameterStaging != staging || draw.cachedParameterRevision != staging.revision()) {
                bindings = importPreparedBindings(draw, draw.program, staging, draw.bufferBindings,
                        draw.sampledBindings, NO_IMAGES, staging.revision());
            }
            pending = draw.pending;
            input = draw.input;
            begin();
            int count = draw.count;
            int instances = draw.instances;
            if (!material.hasTrackedDrawInputs()) {
                VertexBuffer indices = mesh.getNumLodLevels() > 0 ? mesh.getLodLevel(geometry.getLodLevel())
                        : mesh.getBuffer(VertexBuffer.Type.Index);
                count = indices == null ? mesh.getVertexCount() : indices.getData().limit();
                instances = Math.max(1, mesh.getInstanceCount());
            }
            device.drawPrepared(draw.submission, bindings, count, instances);
            statistics.onMeshDrawn(mesh, geometry.getLodLevel(), instances);
            scope.ordinal++;
            if (VulkanDrv.DRAW_DIAGNOSTICS) {
                retainedGeometryHits++;
            }
            if (recordIndex != 0) {
                scope.group.prefer(frameBuffer, draw);
            }
            return true;
        }
        return false;
    }

    private boolean watchTextureStorage(VulkanSampledDependencies dependencies, Image image, RGITexture handle) {
        if (image == null) {
            return true;
        }
        ImportedTexture imported = textures.get(image);
        if (imported == null || imported.handle != handle) {
            return false;
        }
        imported.storage.watch(dependencies);
        return true;
    }

    private void captureRetainedMaterial(SourceScope scope, PreparedDraw draw, Shader shader, Mesh mesh, int lod) {
        if (draw.retainedStorage != null) {
            draw.retainedStorage.close();
            draw.retainedStorage = null;
        }
        draw.retainedTexturesValid = false;
        if (draw.retainedMaterial != null) {
            draw.retainedMaterial.close();
            draw.retainedMaterial = null;
        }
        if (scope.materialInputs != null || scope.geometry == null || scope.manager == null || draw.ordinal != 0
                || !VulkanRetainedMaterial.eligible(scope.geometry, scope.manager)
                || VulkanRetainedMaterial.estimatedBytes(scope.geometry, scope.manager) > draw.retainedCapacity) {
            return;
        }
        for (String name : device.usedParameters(draw.program.handle)) {
            if (shader.getUniform(name).getClass() != Uniform.class
                    || (!name.startsWith("m_") && shader.getUniform(name).getBinding() == null)) {
                return;
            }
        }
        for (int i = 0; i < draw.program.sampledSlots.length; i++) {
            VulkanUniformSlot sampled = draw.program.sampledSlots[i];
            if (!sampled.name.startsWith("m_")
                    || scope.geometry.getMaterial().getParamValue(sampled.name.substring(2)) == null) {
                return;
            }
            Object value = sampled.get(shader).getValue();
            int unit = value instanceof Integer ? (Integer) value : -1;
            Texture texture = sampledTexture(draw.program, i, unit);
            if (texture == null || texture.getImage() == null) {
                return;
            }
            draw.retainedImages[i] = texture.getImage();
        }
        // Parameter preparation must stay source-owned on this path. An automatic
        // matrix update cannot import another material's values from shared Shader.
        draw.parameterState.update(shader);
        try {
            draw.retainedMaterial = new VulkanRetainedMaterial(scope.geometry, scope.manager, shader,
                    device.usedParameters(draw.program.handle),
                    retainedInputCache, retainedLayoutCache);
            draw.retainedMaterial.captureDrawInputs(scope.geometry);
        } catch (UnsupportedOperationException unsupported) {
            return;
        }
        draw.retainedMesh = mesh;
        draw.retainedMode = mesh.getMode();
        draw.retainedLod = lod;
        draw.retainedAnisotropy = defaultAnisotropicFilter;
        draw.retainedAlphaToCoverage = alphaToCoverage;
        if (draw.retainedImages.length != 0) {
            draw.retainedStorage = new VulkanSampledDependencies(() -> draw.retainedTexturesValid = false);
            for (int i = 0; i < draw.retainedImages.length; i++) {
                if (!watchTextureStorage(draw.retainedStorage, draw.retainedImages[i], draw.sampledBindings[i].texture)) {
                    draw.retainedStorage.close();
                    draw.retainedStorage = null;
                    return;
                }
            }
        }
        draw.retainedTexturesValid = true;
        draw.retainedAutomatic = draw.parameterState.createAutomaticValues(shader);
        if (VulkanDrv.DRAW_DIAGNOSTICS) {
            retainedGeometryCaptures++;
        }
    }

    @Override
    public boolean RGILegacyPreparedDraw(Shader shader, RenderState state, Mesh mesh,
            int lod, int instances, VertexBuffer[] instanceData, VertexBuffer indices) {
        PreparedDraw draw = prepareCachedDraw(shader, state, mesh, instanceData, indices, false);
        if (draw == null) {
            return false;
        }
        SourceScope scope = sourceScopes.get(sourceDepth - 1);
        draw.indexed = indices != null;
        draw.vertices = mesh.getVertexCount();
        draw.count = draw.indexed ? indices.getData().limit() : draw.vertices;
        draw.instances = instances;
        device.drawPrepared(draw.submission, bindings, draw.count, draw.instances);
        if (scope.depthInputs && scope.capturing == null) {
            captureMaterialInputs(scope, draw, shader);
        } else if (retainedGeometryEnabled) {
            captureRetainedMaterial(scope, draw, shader, mesh, lod);
            if (draw.retainedMaterial == null) {
                captureMaterialInputs(scope, draw, shader);
            } else if (draw.materialInputs != null) {
                draw.materialInputs.dependencies.close();
                draw.materialInputs = null;
            }
            captureSequenceDraw(scope, draw, shader, mesh, lod);
        }
        return true;
    }

    @Override
    public boolean RGILegacyPreparedIndirectDraw(Shader shader, RenderState state, Mesh mesh,
            int lod, VertexBuffer[] instanceData, VertexBuffer indices, RGIBuffer commands,
            long byteOffset, int drawCount, RGIBuffer countBuffer, RGIBuffer statistics,
            int[] sourceVertexCounts) {
        PreparedDraw draw = prepareCachedDraw(shader, state, mesh, instanceData, indices, true);
        if (draw == null) {
            return false;
        }
        device.drawPreparedIndirect(draw.submission, bindings, commands, byteOffset, drawCount,
                countBuffer, 0, statistics, sourceVertexCounts, mesh.getVertexCount());
        this.statistics.onIndirectMeshDrawn();
        if (draw.retainedCapacity != 0) {
            captureMaterialInputs(sourceScopes.get(sourceDepth - 1), draw, shader);
        }
        return true;
    }

    private PreparedDraw prepareCachedDraw(Shader shader, RenderState state, Mesh mesh,
            VertexBuffer[] instanceData, VertexBuffer indices, boolean indirect) {
        if (sourceDepth == 0) {
            return null;
        }
        check();
        SourceScope scope = sourceScopes.get(sourceDepth - 1);
        int ordinal = scope.ordinal++;
        if (scope.depthOnly && !scope.depthDraw && !scope.depthInputs) {
            return null;
        }
        // Hybrid draws have multiple topologies. Writable resources retain the
        // ordered preparation path until their hazard contracts are cached too.
        if (mesh.getMode() == Mesh.Mode.Hybrid || mesh.getLineWidth() != 1 || !scope.group.active) {
            return null;
        }
        Program program = program(shader);
        if (!program.images.isEmpty() || (!program.blocks.isEmpty()
                && (!preparedReadOnlyBuffers || !program.readOnlyBlocks))) {
            return null;
        }
        PreparedDraw draw = null;
        PreparedDraw replacement = null;
        int sampledVariants = 0;
        for (PreparedDraw candidate : scope.group.recordsFor(frameBuffer)) {
            if (candidate.program == program && candidate.target == frameBuffer && candidate.ordinal == ordinal
                    && candidate.indirect == indirect) {
                // Temporal effects and applications can alternate stable sampled
                // bindings. Keep a small, budgeted working set instead of destroying
                // the other Draw on every switch. This runs only after early reuse
                // missed; unchanged Draws do not maintain an LRU or scan this set.
                if (candidate.retainedMaterial != null && candidate.retainedTexturesValid
                        && candidate.retainedMaterial.canRetainSampledVariant()) {
                    sampledVariants++;
                    replacement = candidate;
                    continue;
                }
                draw = candidate;
                break;
            }
        }
        if (draw == null && sampledVariants >= 4) {
            draw = replacement;
        }
        if (draw != null && scope.capturing != null && scope.capturing.charge > draw.sequenceCapacity) {
            PreparedDraw undersized = draw;
            preparedDraws.removeIf(candidate -> candidate == undersized);
            draw = null;
        }
        if (draw == null) {
            draw = new PreparedDraw();
            draw.program = program;
            draw.target = frameBuffer;
            draw.ordinal = ordinal;
            draw.indirect = indirect;
            draw.parameterReuse = new VulkanParameterReuse(preparedSequence++);
            draw.charge = 512L + program.parameters.byteSize() + program.parameters.members.size() * 64L
                    + program.sampledSlots.length * 64L + program.blocks.size() * 64L;
            if (indirect && scope.geometry instanceof com.jme3.renderer.gpuscene.GpuSceneGeometry
                    && scope.materialShader == shader && scope.materialBufferUnits == 0 && ordinal == 0) {
                draw.retainedCapacity = VulkanRetainedMaterial.estimatedBytes(scope.geometry, scope.manager);
                draw.charge += draw.retainedCapacity + program.parameters.byteSize()
                        + program.sampledSlots.length * 32L + 128L;
            } else if (!indirect && scope.geometry != null && VulkanRetainedMaterial.eligibleInputs(scope.geometry, scope.manager)) {
                draw.retainedCapacity = VulkanRetainedMaterial.estimatedBytes(scope.geometry, scope.manager);
                draw.retainedImages = new Image[program.sampledSlots.length];
                draw.charge += draw.retainedCapacity + 16L + program.sampledSlots.length * 8L
                        + device.usedParameters(program.handle).size() * 8L
                        + program.automaticUniforms.select(shader).size() * 512L + 64L;
                draw.charge += 64L + device.usedParameters(program.handle).size() * 8L;
                // Plain complete draws and their input-only fallback are mutually
                // exclusive. Lit sequences can retain inputs for light-change misses.
                draw.charge += program.parameters.byteSize() + program.sampledSlots.length * 32L + 128L;
                if (!VulkanRetainedMaterial.eligible(scope.geometry, scope.manager)) {
                    draw.charge += draw.retainedCapacity;
                }
                draw.sequenceCapacity = scope.capturing == null ? 0 : scope.capturing.charge;
                draw.charge += draw.sequenceCapacity + program.sampledSlots.length * 256L;
            }
            draw.parameterState = new VulkanParameterStaging(program.parameters,
                    device.usedParameters(program.handle), true);
            draw.sampledBindings = new RGIShaderBindings.SampledTextureBinding[program.sampledSlots.length];
            draw.sampledSources = new Texture[program.sampledSlots.length];
            draw.bufferBindings = new RGIShaderBindings.BufferBinding[program.blocks.size()];
            if (!preparedDraws.add(scope.group, draw)) {
                return null;
            }
        }
        if (sampledVariants != 0) {
            scope.group.prefer(frameBuffer, draw);
        }
        if (draw.sequence != null) {
            draw.sequence.close();
        }
        // Another object using the same program may have a different render state.
        // Its last-pipeline shortcut must not discard this source's valid record.
        PendingPipeline next = pipeline(program, state, mesh.getMode(), mesh.getPatchVertexCount(), frameBuffer,
                draw.pending == null ? program.lastPending : draw.pending);
        pending = next;
        VertexBuffer[] attributes = mesh.getBufferList().getArray();
        VertexBuffer interleaved = mesh.getBuffer(VertexBuffer.Type.InterleavedData);
        ImportedInput previousInput = draw.input;
        if (draw.input == null || !draw.input.storage.isCurrent()
                || !draw.input.snapshot.matches(attributes, instanceData, interleaved, indices)) {
            draw.input = (ImportedInput) RGILegacyVertexInput(mesh, instanceData, indices);
        }
        if (previousInput != draw.input) {
            draw.input.retain();
            if (previousInput != null) {
                previousInput.release();
            }
        }
        if (draw.pending != next || previousInput != draw.input) {
            draw.pipeline = null;
            draw.submission = null;
            draw.pending = next;
        }
        RGIShaderBindings previousBindings = VulkanDrv.DRAW_DIAGNOSTICS ? draw.cachedBindings : null;
        boolean previousPreparing = preparingBindings;
        preparingBindings = true;
        try {
            bindings = importShaderBindings(shader, program, draw);
        } finally {
            preparingBindings = previousPreparing;
        }
        if (VulkanDrv.DRAW_DIAGNOSTICS) {
            if (!program.blocks.isEmpty()) {
                preparedBufferDraws++;
            }
            if (previousBindings == bindings && draw.pipeline != null) {
                preparedDrawHits++;
            } else {
                preparedDrawMisses++;
            }
        }
        input = draw.input;
        if (draw.pipeline == null) {
            prepareDraw();
            draw.pipeline = pending.resolvedPipeline;
        } else {
            begin();
        }
        if (VulkanDrv.DRAW_DIAGNOSTICS && scope.depthDraw) {
            depthDraws++;
            if (draw.submission != null) {
                depthSubmissionHits++;
            }
        }
        if (draw.submission == null) {
            draw.submission = device.prepareSubmission(draw.pipeline, draw.input.handle);
            if (VulkanDrv.DRAW_DIAGNOSTICS) {
                preparedSubmissionBuilds++;
            }
        }
        return draw;
    }

    private RGIShaderBindings importShaderBindings(Shader shader, Program program, BindingState state) {
        VulkanParameterStaging staging = state.parameterState;
        PreparedDraw prepared = state instanceof PreparedDraw ? (PreparedDraw) state : null;
        MaterialInputs material = sourceDepth == 0 ? null : sourceScopes.get(sourceDepth - 1).materialInputs;
        if (material != null && material.program != program) {
            material = null;
        }
        if (material == null && prepared != null && program.indexedInputs == null
                && prepared.parameterReuse.useShared(preparedFrame)) {
            staging = program.parameterState;
        }
        int changed = material == null ? staging.update(shader) : staging.update(shader, material.parameters);
        if (prepared != null && staging == state.parameterState) {
            prepared.parameterReuse.observe(changed, preparedFrame);
        }
        ByteBuffer parameters = staging.bytes;
        RGIShaderBindings.SampledTextureBinding[] sampled = state.sampledBindings;
        for (int i = 0; i < program.sampledSlots.length; i++) {
            if (material != null && material.sampled[i] != null) {
                if (prepared != null) {
                    prepared.sampledSources[i] = material.textures[i];
                }
                if (sampled[i] != material.sampled[i]) {
                    sampled[i] = material.sampled[i];
                    if (i >= program.firstIndexed) {
                        VulkanTextureTable.Input indexed = program.indexedInputs[i - program.firstIndexed];
                        staging.putTextureIndex(indexed.offset,
                                device.textureIndex(indexed.kind, sampled[i].texture, sampled[i].sampler));
                    }
                    state.bindingRevision++;
                }
                continue;
            }
            VulkanUniformSlot slot = program.sampledSlots[i];
            Texture texture = sampledTexture(program, i, slot.textureUnit(shader));
            if (prepared != null) {
                prepared.sampledSources[i] = texture;
            }
            RGITexture handle = texture == null ? unboundTexture(program, slot.name) : texture(texture, program.compute);
            RGISampler sampling = sampler(texture);
            if (sampled[i] == null || sampled[i].texture != handle || sampled[i].sampler != sampling) {
                if (i >= program.firstIndexed) {
                    VulkanTextureTable.Input indexed = program.indexedInputs[i - program.firstIndexed];
                    staging.putTextureIndex(indexed.offset, device.textureIndex(indexed.kind, handle, sampling));
                }
                sampled[i] = new RGIShaderBindings.SampledTextureBinding(slot.name, handle, sampling);
                state.bindingRevision++;
            }
        }
        RGIShaderBindings.BufferBinding[] blocks = state.bufferBindings;
        RGIShaderBindings.StorageImageBinding[] images = program.imageSlots.length == 0 ? NO_IMAGES
                : new RGIShaderBindings.StorageImageBinding[program.imageSlots.length];
        for (int i = 0; i < program.imageSlots.length; i++) {
            VulkanUniformSlot slot = program.imageSlots[i];
            Object value = slot.get(shader).getValue();
            int unit = value instanceof Integer ? (Integer) value : -1;
            com.jme3.texture.TextureImage image = unit >= 0 && unit < imageUnits.length ? imageUnits[unit] : null;
            if (image == null) {
                throw new IllegalStateException("Missing image binding: " + slot.name);
            }
            images[i] = new RGIShaderBindings.StorageImageBinding(slot.name, importTexture(image.getTexture()),
                    image.getLevel(), Math.max(-1, image.getLayer()), image.getAccess());
        }
        for (int i = 0; i < program.blocks.size(); i++) {
            VulkanShaderReflection.Binding declaration = program.blocks.get(i);
            ShaderBufferBlock block = null;
            String name = null;
            for (String candidate : declaration.names) {
                block = shader.getBufferBlockMap().get(candidate);
                if (block != null) {
                    name = candidate;
                    break;
                }
            }
            boolean uniform = declaration.descriptorType == org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
            if (block == null || block.getBufferObject() == null
                    || (block.getType() == ShaderBufferBlock.BufferType.UniformBufferObject) != uniform) {
                throw new IllegalStateException("Missing or incompatible material buffer block " + declaration.names);
            }
            BufferObject source = block.getBufferObject();
            RGIBuffer handle = RGILegacyBuffer(source);
            RGIShaderBindings.BufferBinding existing = blocks[i];
            if (existing == null || existing.buffer != handle || existing.byteSize != source.getDataSize()
                    || !existing.blockName.equals(name)) {
                blocks[i] = new RGIShaderBindings.BufferBinding(uniform ? RGIShaderBindings.BufferBinding.Kind.UNIFORM
                        : RGIShaderBindings.BufferBinding.Kind.STORAGE, name, declaration.binding, handle, 0, source.getDataSize());
                state.bindingRevision++;
            }
        }
        long parameterRevision = staging.revision();
        if (images.length == 0 && state.cachedBindings != null
                && state.cachedResourceRevision == state.bindingRevision
                && state.cachedParameterStaging == staging
                && state.cachedParameterRevision == parameterRevision) {
            return state.cachedBindings;
        }
        if (state instanceof PreparedDraw && parameters != null && images.length == 0) {
            return importPreparedBindings((PreparedDraw) state, program, staging, blocks, sampled, images, parameterRevision);
        }
        RGIShaderBindings result = device.createImportedShaderBindings(program.handle,
                blocks, sampled, images, parameters, state, state.bindingRevision);
        if (images.length == 0) {
            // Unchanged packed values may reuse their immutable GPU slice, not
            // just the descriptor. Keep one lease per binding state; replacement still
            // retires only after the submitted GPU prefix has completed.
            if (state.cachedBindings != null) {
                transientResources.add(state.cachedBindings);
            }
            state.cachedBindings = result;
            state.cachedResourceRevision = state.bindingRevision;
            state.cachedParameterRevision = parameterRevision;
            state.cachedParameterStaging = staging;
        } else {
            if (state.cachedBindings != null) {
                transientResources.add(state.cachedBindings);
                state.cachedBindings = null;
            }
            transientResources.add(result);
        }
        return result;
    }

    private RGIShaderBindings importPreparedBindings(PreparedDraw draw, Program program, VulkanParameterStaging staging,
            RGIShaderBindings.BufferBinding[] blocks, RGIShaderBindings.SampledTextureBinding[] sampled,
            RGIShaderBindings.StorageImageBinding[] images, long parameterRevision) {
        ByteBuffer parameters = staging.bytes;
        if (draw.cachedResourceRevision != draw.bindingRevision) {
            retirePreparedBindings(draw);
        }
        int vacant = -1;
        for (int i = 0; i < draw.parameterVersions.length; i++) {
            RGIShaderBindings version = draw.parameterVersions[i];
            if (version == null) {
                vacant = i;
                break;
            }
            if (device.updatePreparedParameters(version, parameters)) {
                if (VulkanDrv.DRAW_DIAGNOSTICS) {
                    preparedParameterReuses++;
                }
                draw.cachedBindings = version;
                draw.cachedResourceRevision = draw.bindingRevision;
                draw.cachedParameterRevision = parameterRevision;
                draw.cachedParameterStaging = staging;
                return version;
            }
        }
        RGIShaderBindings result = device.createPreparedShaderBindings(program.handle,
                blocks, sampled, images, parameters, draw, draw.bindingRevision);
        draw.cachedResourceRevision = draw.bindingRevision;
        draw.cachedParameterRevision = parameterRevision;
        draw.cachedParameterStaging = staging;
        if (vacant >= 0) {
            draw.parameterVersions[vacant] = result;
            draw.versionPages[vacant] = device.importedParameterPage(result);
            retainPreparedPage(draw.versionPages[vacant]);
            draw.cachedBindings = result;
        } else {
            // Repeated source draws can exhaust the completed versions in one
            // GPU prefix. Allocate transient storage rather than overwrite or wait.
            transientResources.add(result);
            draw.cachedBindings = null;
            if (draw.sequence != null) {
                draw.sequence.valid = false;
            }
        }
        return result;
    }

    static Object numericalValue(Uniform uniform) {
        // Uniform's array setters keep their current data separately from value.
        if (uniform.getVarType() != null) {
            switch (uniform.getVarType()) {
                case FloatArray:
                case Vector2Array:
                case Vector3Array:
                case Vector4Array:
                case Matrix3Array:
                case Matrix4Array:
                    return uniform.getMultiData();
                default:
                    break;
            }
        }
        return uniform.getValue();
    }

    @Override
    public void RGISetShaderBindings(RGIShaderBindings value) {
        check();
        bindings = value;
    }

    private RGITexture unboundTexture(Program program, String name) {
        int view = device.sampledViewType(program.handle, name);
        RGITexture existing = unboundTextures.get(view);
        if (existing != null) {
            return existing;
        }
        suspend();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // The texture upload copies all pixels before returning.
            ByteBuffer black = stack.calloc(4);
            black.put(3, (byte) 0xff);
            // Unset legacy samplers read black. Vulkan still requires the
            // descriptor's image view to match the declared sampler dimension.
            if (view == org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D) {
                existing = device.RGICreateTextureResource(new RGITexture.Descriptor(1, 1), black);
            } else if (view == org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_CUBE
                    || view == org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D_ARRAY) {
                int layers = view == org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_CUBE ? 6 : 1;
                ArrayList<ByteBuffer> faces = new ArrayList<>(Collections.nCopies(layers, black));
                Image image = new Image(Image.Format.RGBA8, 1, 1, layers, faces,
                        com.jme3.texture.image.ColorSpace.Linear);
                existing = device.createLayeredTexture(image, false, false, layers == 6);
            } else if (view == org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_3D) {
                Image image = new Image(Image.Format.RGBA8, 1, 1, 1,
                        new ArrayList<>(Collections.singletonList(black)), com.jme3.texture.image.ColorSpace.Linear);
                try (VulkanTextureData data = new VulkanTextureData(image, false, true)) {
                    existing = device.createTexture(data, false);
                }
            } else {
                throw new UnsupportedOperationException("Unbound sampler view is not supported: " + view);
            }
            unboundTextures.put(view, existing);
            return existing;
        }
    }

    private Texture sampledTexture(Program program, int slot, int unit) {
        // Legacy texture units retain independent bindings for each target type.
        // The reflected target is captured once when the program is imported.
        return unit >= 0 && unit < textureUnits.length
                ? textureUnits[unit][program.sampledTargets[slot]] : null;
    }

    private RGITexture texture(Texture texture) {
        return texture(texture, false);
    }

    private RGITexture texture(Texture texture, boolean compute) {
        if (compute) {
            boolean previous = preparingBindings;
            preparingBindings = false;
            try {
                flushDeferredClear();
                suspend();
            } finally {
                preparingBindings = previous;
            }
        } else if (frameBuffer != null) {
            ImportedTarget active = targets.get(frameBuffer);
            if (active != null) {
                for (int i = 0; i < active.images.length; i++) {
                    Image attachment = active.images[i];
                    if (attachment != null && attachment == texture.getImage()) {
                        if (i == active.images.length - 1 && pending != null && !pending.state.isDepthWrite()) {
                            boolean previous = preparingBindings;
                            preparingBindings = false;
                            try {
                                flushDeferredClear();
                                suspend();
                                return device.sampleDepthSnapshot(active.handle);
                            } finally {
                                preparingBindings = previous;
                            }
                        }
                        throw new IllegalStateException("Cannot sample the active framebuffer attachment");
                    }
                }
            }
        }
        RGITexture image = importTexture(texture);
        if (!device.isSampledTextureReady(image, texture.getMinFilter().usesMipMapLevels())) {
            suspend();
            device.prepareSampledTexture(image, texture.getMinFilter().usesMipMapLevels());
        }
        return image;
    }

    /** Resolve native compute bindings through the same image cache as regular draws. */
    void resolveTexture(boolean finishPass, VulkanNativeCompute.Access access) {
        if (finishPass) {
            suspend();
        } else {
            check();
        }
        access.use(device, this::importTexture);
    }

    private RGITexture importTexture(Texture texture) {
        Image image = texture.getImage();
        Objects.requireNonNull(image, "texture image");
        boolean mipmaps = texture.getMinFilter().usesMipMapLevels() && image.getMultiSamples() <= 1;
        boolean srgb = image != null && linearizeSrgb && image.getColorSpace() == com.jme3.texture.image.ColorSpace.sRGB;
        ImportedTexture entry = textures.get(image);
        if (entry == null || entry.revision != image.getContentRevision() || entry.srgb != srgb
                || entry.type != texture.getType() || entry.samples != image.getMultiSamples()) {
            ImportedTarget selected = targets.get(frameBuffer);
            if (deferredClear != 0 && selected != null) {
                for (Image attachment : selected.images) {
                    if (attachment == image) {
                        // Uploading a cleared attachment must not overtake its clear.
                        boolean previous = preparingBindings;
                        preparingBindings = false;
                        try {
                            flushDeferredClear();
                        } finally {
                            preparingBindings = previous;
                        }
                        break;
                    }
                }
            }
            suspend();
            ImportedTexture replacement = new ImportedTexture();
            if (emptyImage(image)) {
                replacement.handle = device.createAttachmentImage(image, mipmaps, texture.getType());
            } else if (texture instanceof Texture2D || texture instanceof Texture3D) {
                try (VulkanTextureData data = new VulkanTextureData(image, mipmaps, texture instanceof Texture3D)) {
                    if (entry != null && device.updateTextureData(entry.handle, data, srgb)) {
                        replacement.handle = entry.handle;
                    } else {
                        replacement.handle = device.createTexture(data, srgb);
                    }
                }
            } else {
                replacement.handle = device.createLayeredTexture(image, mipmaps, srgb, texture instanceof TextureCubeMap);
            }
            replacement.mipmaps = mipmaps;
            replacement.srgb = srgb;
            replacement.type = texture.getType();
            replacement.samples = image.getMultiSamples();
            replacement.revision = image.getContentRevision();
            if (entry != null) {
                if (entry.handle != replacement.handle) {
                    entry.storage.replaced();
                    transientResources.add(entry.handle);
                } else {
                    replacement.storage = entry.storage;
                }
            }
            entry = replacement;
            textures.put(image, entry);
        } else if (mipmaps && !entry.mipmaps) {
            suspend();
            RGITexture replacement = device.withMipmaps(entry.handle);
            if (replacement != entry.handle) {
                entry.storage.replaced();
                transientResources.add(entry.handle);
                entry.handle = replacement;
            }
            entry.mipmaps = true;
        }
        return entry.handle;
    }

    private static boolean emptyImage(Image image) {
        for (ByteBuffer data : image.getData()) {
            if (data != null) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void RGIDeleteImage(Image image) {
        suspend();
        ImportedTexture entry = textures.remove(image);
        if (entry != null) {
            entry.storage.replaced();
            transientResources.add(entry.handle);
        }
    }

    @Override
    public void RGIModifyTexture(Texture destination, Image source, int x, int y) {
        if (!(destination instanceof Texture2D)) {
            throw new UnsupportedOperationException("Use the volume-region API for 3D textures");
        }
        Objects.requireNonNull(source, "source");
        RGIModifyTexture((Texture2D) destination, source, x, y, 0, 0, source.getWidth(), source.getHeight());
    }

    @Override
    public void RGIModifyTexture(Texture2D destination, Image source, int x, int y,
            int sourceX, int sourceY, int width, int height) {
        suspend();
        Objects.requireNonNull(destination, "destination");
        try (VulkanTextureData data = new VulkanTextureData(source, false)) {
            device.updateTextureRegion(texture(destination), data, x, y, sourceX, sourceY, width, height);
        }
    }

    @Override
    public void RGIUpdateTexture3DRegion(Texture3D source, int x, int y, int z, int width, int height, int depth, ByteBuffer pixels) {
        suspend();
        if (source == null || source.getImage() == null || source.getImage().getFormat() != Image.Format.R32F
                || source.getImage().hasMipmaps() || source.getMinFilter().usesMipMapLevels()) {
            throw new UnsupportedOperationException("Requires a non-mipmapped R32F volume");
        }
        device.updateVolumeRegion(texture(source), x, y, z, width, height, depth, pixels);
    }

    private RGISampler sampler(Texture texture) {
        RGISampler.Filter min = RGISampler.Filter.NEAREST;
        RGISampler.Filter mag = RGISampler.Filter.NEAREST;
        RGISampler.Wrap s = RGISampler.Wrap.CLAMP_TO_EDGE;
        RGISampler.Wrap t = s;
        RGISampler.Wrap r = s;
        boolean mipmaps = false;
        boolean linearMip = false;
        int anisotropy = 1;
        Texture.ShadowCompareMode comparison = texture == null ? Texture.ShadowCompareMode.Off : texture.getShadowCompareMode();
        if (texture != null) {
            int requested = texture.getAnisotropicFilter() == 0 ? defaultAnisotropicFilter : texture.getAnisotropicFilter();
            anisotropy = Math.max(1, Math.min(requested, maxAnisotropicFilter));
            switch (texture.getMinFilter()) {
                case NearestNoMipMaps:
                case NearestNearestMipMap:
                case NearestLinearMipMap:
                    min = RGISampler.Filter.NEAREST;
                    break;
                default:
                    min = RGISampler.Filter.LINEAR;
            }
            mipmaps = texture.getMinFilter().usesMipMapLevels();
            linearMip = texture.getMinFilter() == Texture.MinFilter.Trilinear || texture.getMinFilter() == Texture.MinFilter.NearestLinearMipMap;
            mag = texture.getMagFilter() == Texture.MagFilter.Nearest ? mag : RGISampler.Filter.LINEAR;
            s = wrap(texture.getWrap(Texture.WrapAxis.S));
            t = wrap(texture.getWrap(Texture.WrapAxis.T));
            if (texture instanceof Texture3D || texture instanceof TextureCubeMap) {
                r = wrap(texture.getWrap(Texture.WrapAxis.R));
            }
        }
        long key = min.ordinal() | (mag.ordinal() << 2) | (s.ordinal() << 4) | (t.ordinal() << 6)
                | (mipmaps ? 1 << 8 : 0) | (linearMip ? 1 << 9 : 0) | (r.ordinal() << 10) | (comparison.ordinal() << 12)
                | ((long) anisotropy << 32);
        if (lastSampler != null && lastSamplerKey == key) {
            return lastSampler;
        }
        RGISampler existing = samplers.get(key);
        if (existing == null) {
            existing = device.createSampler(new RGISampler.Descriptor(min, mag, s, t), linearMip,
                    mipmaps ? 1000 : 0.25f, r, comparison, anisotropy);
            samplers.put(key, existing);
        }
        lastSamplerKey = key;
        lastSampler = existing;
        return existing;
    }

    private static RGISampler.Wrap wrap(Texture.WrapMode mode) {
        switch (mode) {
            case Repeat:
                return RGISampler.Wrap.REPEAT;
            case MirroredRepeat:
                return RGISampler.Wrap.MIRRORED_REPEAT;
            case EdgeClamp:
                return RGISampler.Wrap.CLAMP_TO_EDGE;
            default:
                throw new UnsupportedOperationException("Unsupported Vulkan material wrap mode " + mode);
        }
    }

    @Override
    public RGIVertexInput RGILegacyVertexInput(VertexBuffer[] attributes, VertexBuffer interleaved,
            VertexBuffer[] instanceData, VertexBuffer indices) {
        return importVertexInput(null, attributes, interleaved, instanceData, indices);
    }

    @Override
    public RGIVertexInput RGILegacyVertexInput(Mesh mesh, VertexBuffer[] instanceData, VertexBuffer indices) {
        return importVertexInput(mesh, mesh.getBufferList().getArray(),
                mesh.getBuffer(VertexBuffer.Type.InterleavedData), instanceData, indices);
    }

    private RGIVertexInput importVertexInput(Mesh owner, VertexBuffer[] attributes, VertexBuffer interleaved,
            VertexBuffer[] instanceData, VertexBuffer indices) {
        check();
        if (pending == null) {
            throw new IllegalStateException("Prepare the material pipeline before vertex input");
        }
        // Mesh-owned snapshots receive membership/storage/layout notifications.
        // Raw arrays retain membership checks because their callers can mutate them.
        InputKey key = lastInputKey;
        if (key != null && key.program == pending.program && key.attributes == attributes
                && key.instances == instanceData && key.interleaved == interleaved && key.indices == indices
                && lastInput.storage.isCurrent()
                && lastInput.snapshot.matches(attributes, instanceData, interleaved, indices)) {
            return lastInput;
        }
        key = new InputKey(pending.program, attributes, instanceData, interleaved, indices);
        ImportedInput cached = vertexInputs.get(key);
        if (cached != null) {
            if (cached.storage.isCurrent()
                    && cached.snapshot.matches(attributes, instanceData, interleaved, indices)) {
                lastInputKey = key;
                lastInput = cached;
                return cached;
            }
            vertexInputs.remove(key);
            cached.release();
        }
        List<RGIVertexLayout.Attribute> declarations = new ArrayList<>();
        List<RGIVertexInput.Attribute> inputs = new ArrayList<>();
        Map<VertexBuffer, Integer> streams = new IdentityHashMap<>();
        List<VertexBuffer> all = new ArrayList<>(Arrays.asList(attributes));
        if (instanceData != null) {
            all.addAll(Arrays.asList(instanceData));
        }
        StringBuilder signature = new StringBuilder();
        for (VertexBuffer attribute : all) {
            Integer location = pending.program.locations.get("in" + attribute.getBufferType().name());
            if (location == null) {
                continue;
            }
            VertexBuffer storage = interleaved != null && attribute.getStride() != 0 ? interleaved : attribute;
            int slot = streams.computeIfAbsent(storage, ignored -> streams.size());
            declarations.add(new RGIVertexLayout.Attribute(location, slot, attribute.getBufferType(), attribute.getFormat(),
                    attribute.getNumComponents(), attribute.getStride(), attribute.getOffset(), attribute.getInstanceSpan(), attribute.isNormalized()));
            inputs.add(new RGIVertexInput.Attribute(buffer(storage, false), attribute.getBufferType(), attribute.getFormat(),
                    attribute.getNumComponents(), attribute.getStride(), attribute.getOffset(), attribute.getInstanceSpan(), attribute.isNormalized()));
            signature.append(location).append('/').append(slot).append('/').append(attribute.getBufferType())
                    .append('/').append(attribute.getFormat()).append('/').append(attribute.getNumComponents())
                    .append('/').append(attribute.getStride()).append('/').append(attribute.getOffset())
                    .append('/').append(attribute.getInstanceSpan()).append('/').append(attribute.isNormalized()).append(';');
        }
        ImportedInput result = new ImportedInput();
        result.layout = new RGIVertexLayout(declarations.toArray(new RGIVertexLayout.Attribute[0]));
        result.signature = signature.toString();
        boolean byteIndices = indices != null && indices.getFormat() == VertexBuffer.Format.UnsignedByte;
        RGIIndexType indexType = indices == null ? null : byteIndices || indices.getFormat() == VertexBuffer.Format.UnsignedShort
                ? RGIIndexType.UINT16 : indices.getFormat() == VertexBuffer.Format.UnsignedInt ? RGIIndexType.UINT32 : null;
        if (indices != null && indexType == null) {
            throw new UnsupportedOperationException("Vulkan material indices must be unsigned byte, short or int");
        }
        if (byteIndices && vertexAliases.containsKey(indices)) {
            throw new UnsupportedOperationException("Unsigned-byte index views require CPU data for 16-bit conversion");
        }
        result.handle = device.RGICreateVertexInput(new RGIVertexInput.Descriptor(indices == null ? null : buffer(indices, true),
                indexType, indices == null ? 0 : byteIndices ? Math.multiplyExact(indices.getOffset(), 2) : indices.getOffset(),
                inputs.toArray(new RGIVertexInput.Attribute[0])));
        result.snapshot = new VulkanVertexSnapshot(attributes, instanceData, interleaved, indices,
                observeVertexDependencies);
        if (owner != null) {
            result.snapshot.observeMesh(owner, attributes, instanceData);
        }
        for (VertexBuffer source : streams.keySet()) {
            watchVertexStorage(result.storage, source);
        }
        if (indices != null) {
            watchVertexStorage(result.storage, indices);
        }
        vertexInputs.put(key, result);
        lastInputKey = key;
        lastInput = result;
        if (vertexInputs.size() > 1024) {
            Iterator<ImportedInput> oldest = vertexInputs.values().iterator();
            ImportedInput evicted = oldest.next();
            evicted.release();
            oldest.remove();
        }
        return result;
    }

    private void watchVertexStorage(VulkanStorageWatch watch, VertexBuffer source) {
        ImportedBuffer storage = vertexAliases.get(source);
        if (storage != null) {
            watch.add(vertexViewChanges.computeIfAbsent(source, ignored -> new com.jme3.util.ChangeTracker()));
        } else {
            storage = buffers.get(source);
        }
        if (storage == null || storage.retired) {
            throw new IllegalStateException("Vertex storage must be imported before input capture");
        }
        watch.add(storage.storageChanges());
    }

    private RGIBuffer buffer(VertexBuffer source, boolean index) {
        ImportedBuffer shared = vertexAliases.get(source);
        if (shared != null) {
            if (shared.retired) {
                throw new IllegalStateException("Rebind the vertex view after its source storage is recreated or deleted");
            }
            return shared.handle;
        }
        ImportedBuffer entry = buffers.get(source);
        if (entry == null || entry.revision != source.getDataRevision()) {
            // First use and replacements may need a transfer into device-local
            // memory. The next draw resumes with the existing attachment contents.
            if (pass) {
                suspend();
            }
            if (entry != null) {
                entry.storageReplaced();
                transientResources.add(entry.handle);
            }
            entry = new ImportedBuffer();
            // Expand only when uploading changed CPU data. This works without
            // optional native 8-bit index support and keeps cached draws unchanged.
            boolean expandIndices = index && source.getFormat() == VertexBuffer.Format.UnsignedByte;
            ByteBuffer bytes = expandIndices
                    ? VulkanIndexData.expandUnsignedBytes((ByteBuffer) source.getData()) : copy(source.getData());
            try {
                entry.handle = device.RGICreateBufferResource(new RGIBuffer.Descriptor(bytes.remaining(),
                        index ? RGIBuffer.Descriptor.Usage.INDEX : RGIBuffer.Descriptor.Usage.VERTEX), bytes);
            } finally {
                if (expandIndices || !(source.getData() instanceof ByteBuffer)) {
                    org.lwjgl.system.MemoryUtil.memFree(bytes);
                }
            }
            entry.revision = source.getDataRevision();
            buffers.put(source, entry);
        }
        return entry.handle;
    }

    private static ByteBuffer copy(Buffer input) {
        if (input instanceof ByteBuffer) {
            ByteBuffer bytes = ((ByteBuffer) input).duplicate();
            bytes.position(0);
            return bytes;
        }
        int size = input instanceof ShortBuffer ? 2 : 4;
        if (!(input instanceof FloatBuffer) && !(input instanceof IntBuffer) && !(input instanceof ShortBuffer)) {
            throw new UnsupportedOperationException("Unsupported material vertex buffer storage " + input.getClass());
        }
        ByteBuffer bytes = org.lwjgl.system.MemoryUtil.memAlloc(Math.multiplyExact(input.limit(), size)).order(ByteOrder.nativeOrder());
        if (input instanceof FloatBuffer) {
            FloatBuffer source = ((FloatBuffer) input).duplicate();
            source.position(0);
            bytes.asFloatBuffer().put(source);
        } else if (input instanceof IntBuffer) {
            IntBuffer source = ((IntBuffer) input).duplicate();
            source.position(0);
            bytes.asIntBuffer().put(source);
        } else if (input instanceof ShortBuffer) {
            ShortBuffer source = ((ShortBuffer) input).duplicate();
            source.position(0);
            bytes.asShortBuffer().put(source);
        }
        return bytes;
    }

    @Override
    public void RGISetVertexInput(RGIVertexInput value) {
        check();
        if (!(value instanceof ImportedInput)) {
            throw new IllegalArgumentException("Expected imported vertex input");
        }
        input = (ImportedInput) value;
    }

    private void prepareDraw() {
        check();
        if (pending == null || input == null || bindings == null) {
            throw new IllegalStateException("Missing material draw bindings");
        }
        RGIGraphicsPipeline pipeline = pending.resolvedPipeline;
        if (pipeline == null || !input.signature.equals(pending.resolvedLayout)) {
            PipelineKey key = new PipelineKey(pending.state, pending.attachments, input.signature, pending.topology,
                    pending.patchVertices, pending.alphaToCoverage);
            pipeline = pending.program.pipelines.get(key);
            if (pipeline == null) {
                pipeline = device.createGraphicsPipeline(new RGIGraphicsPipeline.Descriptor(pending.program.handle,
                        input.layout, pending.state, pending.topology, pending.patchVertices,
                        pending.attachments.colors, pending.depth, pending.attachments.samples),
                        pending.alphaToCoverage, pending.attachments.srgbWrite);
                pending.program.pipelines.put(key, pipeline);
            }
            pending.resolvedLayout = input.signature;
            pending.resolvedPipeline = pipeline;
        }
        begin();
        device.RGISetGraphicsPipeline(pipeline);
        device.RGISetVertexInput(input.handle);
        device.RGISetShaderBindings(bindings);
    }

    @Override
    public void RGIDrawPrimitive(int firstVertex, int vertexCount, int instanceCount) {
        prepareDraw();
        device.RGIDrawPrimitive(firstVertex, vertexCount, instanceCount);
    }

    @Override
    public void RGIDrawIndexedPrimitive(int firstIndex, int indexCount, int baseVertex, int instanceCount, int firstInstance, int maxVertex) {
        prepareDraw();
        device.RGIDrawIndexedPrimitive(firstIndex, indexCount, baseVertex, instanceCount, firstInstance, maxVertex);
    }

    @Override
    public void RGILegacyDrawState(float lineWidth) {
        check();
        if (lineWidth != 1 && pending != null && pending.state.getLineWidth() != lineWidth) {
            // Mesh-local line width must not mutate a cached material state.
            PendingPipeline adjusted = new PendingPipeline();
            adjusted.program = pending.program;
            adjusted.sourceTopology = pending.sourceTopology;
            adjusted.patchVertices = pending.patchVertices;
            adjusted.state = pending.state.clone();
            adjusted.state.setLineWidth(lineWidth);
            adjusted.depth = pending.depth;
            adjusted.attachments = pending.attachments;
            adjusted.topology = pending.topology;
            adjusted.alphaToCoverage = pending.alphaToCoverage;
            pending = adjusted;
        }
    }

    @Override
    public float RGIGetMaxLineWidth() {
        check();
        return device.maxLineWidth();
    }

    @Override
    public RGIBuffer RGILegacyBuffer(BufferObject source) {
        check();
        // Buffer uploads cannot consume a pending framebuffer clear. Preserve
        // that clear through both adapter and device preparation callbacks.
        boolean previousPreparing = preparingBindings;
        preparingBindings = true;
        try {
            return importBuffer(source);
        } finally {
            preparingBindings = previousPreparing;
        }
    }

    @Override
    public void RGILegacyPrepareBuffer(BufferObject source) {
        RGILegacyBuffer(source);
    }

    private RGIBuffer importBuffer(BufferObject source) {
        ImportedBuffer entry = shaderBuffers.get(source);
        int size = source.getDataSize();
        if (entry == null || entry.size < size) {
            suspend();
            ByteBuffer data = source.getData();
            ImportedBuffer replacement = new ImportedBuffer();
            // Stream limits vary between passes; retain capacity instead of reallocating on shrink.
            replacement.size = size <= 1 << 30 ? VulkanParameterPool.capacityFor(size) : size;
            replacement.handle = device.createLegacyBuffer(data, replacement.size);
            replacement.revision = source.getDataRevision();
            if (entry != null) {
                entry.retired = true;
                entry.storageReplaced();
                transientResources.add(entry.handle);
            }
            shaderBuffers.put(source, replacement);
            acknowledge(source);
            return replacement.handle;
        }
        if (entry.revision != source.getDataRevision() || source.isUpdateNeeded()) {
            // Preserve GPU-written bytes outside the CPU's actual dirty ranges.
            DirtyRegionsIterator ranges = source.getDirtyRegions();
            while (ranges.hasNext()) {
                BufferRegion range = ranges.next();
                if (range == null) {
                    continue;
                }
                if (range.isFullBufferRegion()) {
                    updateImportedBuffer(entry.handle, 0, source.getData());
                    break;
                }
                updateImportedBuffer(entry.handle, range.getStart(), range.getData());
            }
            entry.revision = source.getDataRevision();
            acknowledge(source);
        }
        return entry.handle;
    }

    private void updateImportedBuffer(RGIBuffer handle, long offset, ByteBuffer data) {
        if (!device.legacyBufferContentsMatch(handle, offset, data)) {
            suspend();
            device.RGIUpdateBufferResource(handle, offset, data);
        }
    }

    private static void acknowledge(BufferObject source) {
        DirtyRegionsIterator ranges = source.getDirtyRegions();
        while (ranges.hasNext()) {
            BufferRegion range = ranges.next();
            if (range != null) {
                range.clearDirty();
            }
        }
        source.clearUpdateNeeded();
    }

    @Override
    public void RGISetShaderStorageBufferObject(int bindingPoint, BufferObject source) {
        check();
        if (bindingPoint < 0 || source == null) {
            throw new IllegalArgumentException("Expected a buffer and nonnegative binding point");
        }
        source.setBinding(bindingPoint);
    }

    @Override
    public void RGISetUniformBufferObject(int bindingPoint, BufferObject source) {
        RGISetShaderStorageBufferObject(bindingPoint, source);
    }

    @Override
    public void RGIReadBufferData(BufferObject source, long offset, ByteBuffer destination) {
        // Synchronous legacy readback is a pass boundary, just like the async
        // snapshot path below. GPU Scene counters can be read after a draw.
        suspend();
        device.readBuffer(RGILegacyBuffer(source), offset, destination);
    }

    @Override
    public com.jme3.renderer.rgi.RGISdsmFitter RGICreateSdsmFitter(com.jme3.asset.AssetManager assets) {
        check();
        return new VulkanSdsmFitter(device.RGICreateRenderer(), device, assets, this::suspend);
    }

    @Override
    public com.jme3.renderer.BufferReadback RGIRequestBufferReadback(BufferObject source, long offset, int size) {
        check();
        if (source == null || offset < 0 || size <= 0) {
            throw new IllegalArgumentException("Expected a source, nonnegative offset and positive snapshot size");
        }
        return device.requestBufferReadback(() -> {
            check();
            suspend();
            return RGILegacyBuffer(source);
        }, offset, size);
    }

    @Override
    public boolean RGICopyCompressedBlocks(BufferObject source, Texture2D atlas,
            int x, int y, int width, int height, int bytes) {
        check();
        suspend();
        device.copyCompressedBlocks(RGILegacyBuffer(source), texture(atlas), x, y, width, height, bytes);
        return true;
    }

    @Override
    public void RGIDeleteBuffer(BufferObject source) {
        suspend();
        ImportedBuffer buffer = shaderBuffers.remove(source);
        if (buffer != null) {
            buffer.retired = true;
            buffer.storageReplaced();
            transientResources.add(buffer.handle);
        }
    }

    @Override
    public void RGIUpdateShaderStorageBufferObjectData(BufferObject source) {
        RGILegacyBuffer(source);
    }

    @Override
    public void RGIUpdateUniformBufferObjectData(BufferObject source) {
        RGILegacyBuffer(source);
    }

    @Override
    public void RGIShareVertexBufferStorage(VertexBuffer view, BufferObject source) {
        check();
        ImportedBuffer storage = shaderBuffers.get(source);
        if (view == null || storage == null || storage.retired) {
            throw new IllegalArgumentException("Upload the source buffer before associating its vertex view");
        }
        if (vertexAliases.get(view) == storage) {
            return;
        }
        ImportedBuffer previous = buffers.remove(view);
        if (previous != null) {
            previous.storageReplaced();
            transientResources.add(previous.handle);
        }
        vertexAliases.put(view, storage);
        com.jme3.util.ChangeTracker changes = vertexViewChanges.get(view);
        if (changes != null) {
            changes.invalidate();
        }
    }

    @Override
    public void RGIUpdateBufferData(VertexBuffer source) {
        suspend();
        if (vertexAliases.containsKey(source)) {
            throw new IllegalStateException("Upload the owning shader buffer instead of its non-owning vertex view");
        }
        buffer(source, source.getBufferType() == VertexBuffer.Type.Index);
    }

    @Override
    public void RGIDeleteBuffer(VertexBuffer source) {
        suspend();
        com.jme3.util.ChangeTracker changes = vertexViewChanges.remove(source);
        if (changes != null) {
            changes.invalidate();
        }
        if (vertexAliases.remove(source) != null) {
            return;
        }
        ImportedBuffer storage = buffers.remove(source);
        if (storage != null) {
            storage.storageReplaced();
            transientResources.add(storage.handle);
        }
    }

    @Override
    public void RGIDrawIndexedIndirect(RGIBuffer commands, long offset, int count, RGIBuffer countBuffer,
            long countOffset, RGIBuffer statisticsSource, int[] sourceVertexCounts, int maxVertex) {
        prepareDraw();
        device.RGIDrawIndexedIndirect(commands, offset, count, countBuffer, countOffset, statisticsSource, sourceVertexCounts, maxVertex);
        statistics.onIndirectMeshDrawn();
    }

    @Override
    public void RGIDispatch(int x, int y, int z) {
        suspend();
        if (bindings == null) {
            throw new IllegalStateException("Prepare compute shader bindings before dispatch");
        }
        device.RGISetShaderBindings(bindings);
        device.RGIDispatch(x, y, z);
    }

    @Override
    public void RGIResourceBarrier(int domains) {
        suspend();
        device.RGIResourceBarrier(domains);
    }

    @Override
    public void RGIMemoryBarrier(int barriers) {
        if (barriers != 0) {
            // This compatibility mask uses GL bits; conservatively publish all domains.
            RGIResourceBarrier(RGIBarrier.ALL);
        }
    }
}
