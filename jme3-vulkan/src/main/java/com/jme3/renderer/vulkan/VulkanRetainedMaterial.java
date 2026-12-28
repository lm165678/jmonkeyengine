/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.material.MatParam;
import com.jme3.material.MatParamOverride;
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.material.Technique;
import com.jme3.material.TechniqueDef;
import com.jme3.material.logic.DefaultTechniqueDefLogic;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.rgi.RGIShaderBindings;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.shader.UniformBinding;
import com.jme3.shader.Uniform;
import com.jme3.shader.VarType;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.util.ListMap;
import java.nio.Buffer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Objects;
import java.util.Set;

/** Owner-thread dependency snapshot; never retains its source Geometry. */
final class VulkanRetainedMaterial implements AutoCloseable {
    // Mesh owns its structural fields privately. Subclasses inheriting these
    // accessors have the same notification contract; classify once per class,
    // only while capturing a record, rather than excluding built-in shapes.
    private static final ClassValue<Boolean> TRACKED_MESH = new ClassValue<>() {
        @java.lang.Override
        protected Boolean computeValue(Class<?> type) {
            try {
                for (String name : new String[] {"getMode", "getLineWidth", "getVertexCount",
                        "getTriangleCount", "getInstanceCount", "getNumLodLevels", "getBufferList", "getDrawChanges"}) {
                    if (type.getMethod(name).getDeclaringClass() != Mesh.class) {
                        return false;
                    }
                }
                return type.getMethod("getBuffer", VertexBuffer.Type.class).getDeclaringClass() == Mesh.class
                        && type.getMethod("getLodLevel", int.class).getDeclaringClass() == Mesh.class;
            } catch (ReflectiveOperationException | SecurityException unsupported) {
                return false;
            }
        }
    };

    private static final String[] VIEW_SELECTED = {
        "GiSpecularOcclusion", "GiEnvironmentSpecular", "TerrainDetailPreservation",
        "EnvironmentLighting", "BakedDirectionalShadows", "TileBasedShadows", "GiBakedDirect"
    };
    final Material material;
    final Shader shader;
    private final Technique technique;
    private final long materialVersion;
    private boolean techniqueValid = true;
    private final Runnable techniqueChanged = () -> techniqueValid = false;
    private final RenderState additional;
    private final RenderState base;
    private final RenderState forced;
    private final boolean trackForcedState;
    private boolean additionalDirty;
    private boolean additionalValid = true;
    private boolean fixedStatesValid = true;
    private final Runnable additionalChanged = () -> additionalDirty = true;
    private final Runnable fixedStateChanged = () -> fixedStatesValid = false;
    private final RenderState additionalSnapshot;
    private final VulkanMaterialInputs materialInputs;
    private boolean closed;
    private final VulkanInputDependencies inputChanges = new VulkanInputDependencies();
    private long inputVersion;
    private Mesh drawMesh;
    private Mesh.Mode drawMode;
    private int drawLod;
    private VertexBuffer[] drawAttributes;
    private VertexBuffer drawIndices;
    private VulkanVertexSnapshot drawVertices;
    private boolean trackedDrawVertices;
    private com.jme3.util.ChangeTracker meshChanges;
    private boolean meshStructureValid = true;
    private final Runnable meshChanged = () -> meshStructureValid = false;
    private long drawResourceVersion;
    private MatParamOverride[] worldSources;
    private MatParamOverride[] managerSources;
    private boolean trackedOverrides = true;
    private final Override[] world;
    private final Override[] managerOverrides;
    private final EnumMap<Shader.ShaderType, String> names;
    private final EnumMap<Shader.ShaderType, String> languages;
    private final Shader.ShaderType[] stages;
    private final Shader.ShaderType[] languageStages;
    private final ArrayList<UniformBinding> worldBindings;
    private final boolean mirrored;
    private final boolean indexedRequested;
    private final VulkanUniformLayout uniformLayout;

    static long estimatedBytes(Geometry geometry, RenderManager manager) {
        long bytes = 1280;
        ListMap<String, MatParam> values = geometry.getMaterial().getParamsMap();
        for (int i = 0; i < values.size(); i++) {
            bytes += parameterBytes(values.getValue(i));
        }
        for (MatParamOverride value : geometry.getWorldMatParamOverrides().getArray()) {
            bytes += parameterBytes(value);
        }
        for (MatParamOverride value : manager.getForcedMatParams().getArray()) {
            bytes += parameterBytes(value);
        }
        // Complete records also retain the coalesced mesh/source subscriptions.
        return bytes + 256L + geometry.getMesh().getBufferList().size() * 128L;
    }

    private static long parameterBytes(MatParam parameter) {
        Object value = parameter.getValue();
        return 192L + (value != null && value.getClass().isArray()
                ? 96L * java.lang.reflect.Array.getLength(value) : 0L);
    }

    static boolean eligible(Geometry geometry, RenderManager manager) {
        if (!eligibleInputs(geometry, manager)) {
            return false;
        }
        Material material = geometry.getMaterial();
        Technique technique = material.getActiveTechnique();
        if (technique.getDef().isUsingShaderNodes()
                || technique.getDef().getLogic().getClass() != DefaultTechniqueDefLogic.class
                || material.getParamValue("GiIrradiance") != null) {
            return false;
        }
        for (String name : VIEW_SELECTED) {
            if (technique.getDef().getShaderParamDefineId(name) != null) {
                return false;
            }
        }
        return true;
    }

    /** Shader selection and the standard dynamic lighting callback still execute. */
    static boolean eligibleInputs(Geometry geometry, RenderManager manager) {
        Material material = geometry.getMaterial();
        Technique technique = material.getActiveTechnique();
        if ((!trackedGeometry(geometry) && !(geometry instanceof com.jme3.renderer.gpuscene.GpuSceneGeometry))
                || material.getClass() != Material.class
                || technique == null || technique.getClass() != Technique.class
                || technique.getDef().getClass() != TechniqueDef.class
                || technique.getDef().isNoRender()
                || manager.hasTransparentVolumetricFog()
                || !trackedState(material.getAdditionalRenderState())
                || !trackedState(technique.getDef().getRenderState())
                || !trackedState(manager.getForcedRenderState())) {
            return false;
        }
        // Input reuse does not skip the Java callback. Complete callback reuse
        // separately requires a dependency provider; shader names are irrelevant.
        // Generated node shaders enter here after ordinary variant selection;
        // the complete sequence also validates the selected Shader and sources.
        for (MatParamOverride value : geometry.getWorldMatParamOverrides().getArray()) {
            if (!supportedOverride(value)) {
                return false;
            }
        }
        for (MatParamOverride value : manager.getForcedMatParams().getArray()) {
            if (!supportedOverride(value)) {
                return false;
            }
        }
        return true;
    }

    static boolean trackedMesh(Mesh mesh) {
        return TRACKED_MESH.get(mesh.getClass());
    }

    static boolean trackedGeometry(Geometry geometry) {
        // Picture only adds size/texture convenience setters; its actual draw
        // still uses Geometry's tracked mesh, transform and material inputs.
        return geometry.getClass() == Geometry.class || geometry.getClass() == com.jme3.ui.Picture.class;
    }

    private static boolean trackedState(RenderState state) {
        return state == null || state.getClass() == RenderState.class;
    }

    private static boolean supportedOverride(MatParamOverride value) {
        return value.getClass() == MatParamOverride.class
                && !(value.isEnabled() && value.getName().equals("GiIrradiance") && value.getValue() != null);
    }

    VulkanRetainedMaterial(Geometry geometry, RenderManager manager, Shader shader, Set<String> usedParameters) {
        this(geometry, manager, shader, usedParameters, null);
    }

    VulkanRetainedMaterial(Geometry geometry, RenderManager manager, Shader shader, Set<String> usedParameters,
            VulkanMaterialInputs.Cache inputCache) {
        this(geometry, manager, shader, usedParameters, inputCache, null);
    }

    VulkanRetainedMaterial(Geometry geometry, RenderManager manager, Shader shader, Set<String> usedParameters,
            VulkanMaterialInputs.Cache inputCache, VulkanUniformLayout.Cache layoutCache) {
        this(geometry, manager, shader, usedParameters, inputCache, layoutCache, true);
    }

    // Input-only depth snapshots never replay fixed state. The live draw already
    // applied it, and the shared scratch state is rewritten for every geometry.
    VulkanRetainedMaterial(Geometry geometry, RenderManager manager, Shader shader, Set<String> usedParameters,
            VulkanMaterialInputs.Cache inputCache, VulkanUniformLayout.Cache layoutCache, boolean trackForcedState) {
        this.trackForcedState = trackForcedState;
        this.material = geometry.getMaterial();
        indexedRequested = material.isBindlessTextures();
        this.shader = shader;
        technique = material.getActiveTechnique();
        TechniqueDef def = technique.getDef();
        materialVersion = material.getContentRevision();
        additional = material.getAdditionalRenderState();
        base = def.getRenderState();
        forced = manager.getForcedRenderState();
        additionalSnapshot = additional == null ? null : additional.clone();
        names = new EnumMap<>(Shader.ShaderType.class);
        names.putAll(def.getShaderProgramNamesView());
        languages = new EnumMap<>(Shader.ShaderType.class);
        languages.putAll(def.getShaderProgramLanguagesView());
        stages = names.keySet().toArray(new Shader.ShaderType[0]);
        languageStages = languages.keySet().toArray(new Shader.ShaderType[0]);
        worldBindings = new ArrayList<>(def.getWorldBindingsView());
        mirrored = mirrored(geometry);
        uniformLayout = layoutCache == null ? new VulkanUniformLayout(shader, usedParameters)
                : layoutCache.acquire(shader, usedParameters);
        materialInputs = inputCache == null ? new VulkanMaterialInputs(material)
                : inputCache.acquire(material);
        // Shared material inputs are consumed directly in matchesTracked().
        // Broadcasting their edits to each draw would dirty unrelated overrides.
        try {
            worldSources = geometry.getWorldMatParamOverrides().getArray();
            managerSources = manager.getForcedMatParams().getArray();
            world = overrides(worldSources);
            managerOverrides = overrides(managerSources);
            inputVersion = inputChanges.version();
            drawResourceVersion = inputChanges.resourceVersion();
            def.getChangeTracker().addListener(techniqueChanged);
            if (additional != null) {
                additional.getChangeTracker().addListener(additionalChanged);
            }
            if (base != null) {
                base.getChangeTracker().addListener(fixedStateChanged);
            }
            if (trackForcedState && forced != null) {
                forced.getChangeTracker().addListener(fixedStateChanged);
            }
            RenderState.DEFAULT.getChangeTracker().addListener(fixedStateChanged);
        } catch (RuntimeException | Error failure) {
            inputChanges.close();
            uniformLayout.close();
            closeParameterInputs();
            materialInputs.close();
            throw failure;
        }
    }

    /** Records mesh mutations without polling vertex layouts during replay. */
    void captureDrawInputs(Geometry geometry) {
        if (drawVertices != null) {
            throw new IllegalStateException("Draw inputs are already captured");
        }
        drawMesh = geometry.getMesh();
        drawMode = drawMesh.getMode();
        drawLod = geometry.getLodLevel();
        drawAttributes = drawMesh.getBufferList().getArray();
        drawIndices = drawMesh.getNumLodLevels() > 0 ? drawMesh.getLodLevel(drawLod)
                : drawMesh.getBuffer(VertexBuffer.Type.Index);
        drawVertices = new VulkanVertexSnapshot(drawAttributes, null,
                drawMesh.getBuffer(VertexBuffer.Type.InterleavedData), drawIndices, true);
        trackedDrawVertices = true;
        for (VertexBuffer buffer : drawAttributes) {
            inputChanges.addResource(buffer);
            trackedDrawVertices &= buffer.getClass() == VertexBuffer.class;
        }
        if (drawIndices != null) {
            inputChanges.addResource(drawIndices);
            trackedDrawVertices &= drawIndices.getClass() == VertexBuffer.class;
        }
        // A single consumption acknowledges all edits preceding this draw. Do not
        // retain Geometry: the draw cache owns it only through a weak source key.
        inputVersion = inputChanges.version();
        drawResourceVersion = inputChanges.resourceVersion();
        if (trackedMesh(drawMesh) && trackedDrawVertices) {
            meshChanges = drawMesh.getDrawChanges();
            meshChanges.addListener(meshChanged);
        }
    }

    /** Only used after matchesTrackedInputs has accepted this recorded mesh. */
    boolean hasTrackedDrawInputs() {
        return meshChanges != null;
    }

    /** A bounded alternate Draw can retain a still-live sampled binding. */
    boolean canRetainSampledVariant() {
        return meshChanges != null && meshStructureValid && techniqueValid && fixedStatesValid
                && !additionalDirty && additionalValid
                && inputChanges.areResourcesCurrent(drawResourceVersion)
                && materialInputs.hasOnlySampledChanges();
    }

    private boolean matchesDrawInputs(Geometry geometry) {
        if (drawVertices == null) {
            return true;
        }
        if (meshChanges != null) {
            return meshStructureValid && geometry.getLodLevel() == drawLod;
        }
        if (geometry.getLodLevel() != drawLod
                || drawMesh.getMode() != drawMode || drawMesh.getBufferList().getArray() != drawAttributes) {
            return false;
        }
        VertexBuffer indices = drawMesh.getNumLodLevels() > 0 ? drawMesh.getLodLevel(drawLod)
                : drawMesh.getBuffer(VertexBuffer.Type.Index);
        if (indices != drawIndices) {
            return false;
        }
        // matchesTracked already rejected mutations of tracked vertex buffers.
        // Custom buffers still require their layout comparison.
        return trackedDrawVertices
                || drawVertices.matches(drawAttributes, null,
                        drawMesh.getBuffer(VertexBuffer.Type.InterleavedData), indices);
    }

    boolean matches(Geometry geometry, RenderManager manager) {
        return matches(geometry, manager, false);
    }

    /**
     * Material-only reuse runs after shader selection. Scoped parameter bindings
     * may restore and recreate MatParams between draws without changing their
     * values; validate their contents rather than treating every setter as a miss.
     */
    boolean matchesInputs(Geometry geometry, RenderManager manager) {
        return matches(geometry, manager, true);
    }

    /** Only for a live cache group subscribed to Geometry binding replacements. */
    boolean matchesTrackedInputs(Geometry geometry, RenderManager manager) {
        return matchesTracked(geometry, manager, true);
    }

    private boolean matches(Geometry geometry, RenderManager manager, boolean reboundInputs) {
        if (geometry.getMaterial() != material || (drawMesh != null && geometry.getMesh() != drawMesh)) {
            return false;
        }
        return matchesTracked(geometry, manager, reboundInputs);
    }

    private boolean matchesTracked(Geometry geometry, RenderManager manager, boolean reboundInputs) {
        // Mesh buffers and override images share one mutation latch. Validate it
        // before structural reuse; no second subscription or resource walk is needed.
        if (!inputChanges.areResourcesCurrent(drawResourceVersion)
                || !matchesDrawInputs(geometry)
                || material.getActiveTechnique() != technique
                || (!reboundInputs && material.getContentRevision() != materialVersion)
                || !techniqueValid || !fixedStatesValid
                || manager.hasTransparentVolumetricFog() || material.isBindlessTextures() != indexedRequested
                || manager.getForcedRenderState() != forced
                || material.getAdditionalRenderState() != additional
                || technique.getDef().getRenderState() != base
                || !matchesAdditionalState()
                || mirrored(geometry) != mirrored) {
            return false;
        }
        TechniqueDef def = technique.getDef();
        if (def.getDrawLayoutRevision() < 0
                && (!sameStages(names, def.getShaderProgramNamesView(), stages)
                || !sameStages(languages, def.getShaderProgramLanguagesView(), languageStages)
                || !worldBindings.equals(def.getWorldBindingsView()))) {
            return false;
        }
        if (!uniformLayout.matches()) {
            return false;
        }
        if (!materialInputs.matches()) {
            return false;
        }
        MatParamOverride[] currentWorld = geometry.getWorldMatParamOverrides().getArray();
        MatParamOverride[] currentManager = manager.getForcedMatParams().getArray();
        // SafeArrayList edits replace its snapshot. Parameter setters publish to
        // inputChanges, so unchanged memberships need no per-override validation.
        if (!trackedOverrides || !inputChanges.isCurrent(inputVersion) || worldSources != currentWorld || managerSources != currentManager) {
            if (!matches(world, currentWorld) || !matches(managerOverrides, currentManager)) {
                return false;
            }
            worldSources = currentWorld;
            managerSources = currentManager;
            inputVersion = inputChanges.version();
        }
        return true;
    }

    private boolean matchesAdditionalState() {
        if (additionalDirty) {
            additionalValid = additionalSnapshot != null && additionalSnapshot.hasSameConfiguration(additional);
            additionalDirty = false;
        }
        return additionalValid;
    }

    private static boolean mirrored(Geometry geometry) {
        return (geometry.getWorldScale().x < 0) ^ (geometry.getWorldScale().y < 0)
                ^ (geometry.getWorldScale().z < 0);
    }

    private static boolean sameStages(EnumMap<Shader.ShaderType, String> saved,
            java.util.Map<Shader.ShaderType, String> current, Shader.ShaderType[] stages) {
        if (saved.size() != current.size()) {
            return false;
        }
        for (Shader.ShaderType stage : stages) {
            if (saved.get(stage) != current.get(stage)) {
                return false;
            }
        }
        return true;
    }

    private Override[] overrides(MatParamOverride[] values) {
        Override[] result = new Override[values.length];
        try {
            for (int i = 0; i < result.length; i++) {
                result[i] = new Override(values[i]);
                Parameter parameter = result[i].parameter;
                trackedOverrides &= parameter.texture == null || parameter.textureChanges != null;
            }
            return result;
        } catch (RuntimeException | Error failure) {
            for (Override value : result) {
                if (value != null) {
                    value.parameter.close();
                }
            }
            throw failure;
        }
    }

    private boolean matches(Override[] captured, MatParamOverride[] values) {
        if (captured.length != values.length) {
            return false;
        }
        for (int i = 0; i < values.length; i++) {
            if (captured[i].enabled != values[i].isEnabled() || !captured[i].parameter.matches(values[i])) {
                return false;
            }
        }
        return true;
    }

    @java.lang.Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        technique.getDef().getChangeTracker().removeListener(techniqueChanged);
        if (additional != null) {
            additional.getChangeTracker().removeListener(additionalChanged);
        }
        if (base != null) {
            base.getChangeTracker().removeListener(fixedStateChanged);
        }
        if (trackForcedState && forced != null) {
            forced.getChangeTracker().removeListener(fixedStateChanged);
        }
        RenderState.DEFAULT.getChangeTracker().removeListener(fixedStateChanged);
        if (meshChanges != null) {
            meshChanges.removeListener(meshChanged);
        }
        uniformLayout.close();
        inputChanges.close();
        closeParameterInputs();
        materialInputs.close();
        if (drawVertices != null) {
            drawVertices.close();
        }
    }

    private void closeParameterInputs() {
        if (world != null) {
            for (Override value : world) {
                value.parameter.close();
            }
        }
        if (managerOverrides != null) {
            for (Override value : managerOverrides) {
                value.parameter.close();
            }
        }
    }

    private final class Override {
        final boolean enabled;
        final Parameter parameter;

        Override(MatParamOverride value) {
            enabled = value.isEnabled();
            parameter = new Parameter(value);
        }
    }

    private final class Parameter {
        MatParam source;
        final VarType type;
        final String name;
        final Object value;
        final boolean array;
        final Texture texture;
        final Image image;
        final Texture.MinFilter min;
        final Texture.MagFilter mag;
        final Texture.WrapMode s;
        final Texture.WrapMode t;
        final Texture.WrapMode r;
        final Texture.ShadowCompareMode compare;
        final int anisotropy;
        com.jme3.util.ChangeTracker changes;
        final com.jme3.util.ChangeTracker textureChanges;
        long valueRevision;
        long textureRevision;

        private final Runnable invalidated = this::invalidate;
        private com.jme3.util.ChangeTracker bindingChanges;

        Parameter(MatParam source) {
            if (source.getClass() != MatParam.class && source.getClass() != MatParamOverride.class
                    && source.getClass() != com.jme3.material.MatParamTexture.class) {
                throw new UnsupportedOperationException("Custom material parameter needs its own mutation contract");
            }
            this.source = source;
            changes = source.getChangeTracker();
            valueRevision = changes.getRevision();
            type = source.getVarType();
            name = source.getName();
            Object original = source.getValue();
            if (original instanceof Buffer || source.getVarType().isImageType()
                    || source.getVarType() == com.jme3.shader.VarType.UniformBufferObject
                    || source.getVarType() == com.jme3.shader.VarType.ShaderStorageBufferObject) {
                throw new UnsupportedOperationException("Retained material needs tracked numeric or sampled inputs");
            }
            texture = original instanceof Texture ? (Texture) original : null;
            textureChanges = texture != null && VulkanSampledState.tracked(texture)
                    ? texture.getChangeTracker() : null;
            textureRevision = textureChanges == null ? 0 : textureChanges.getRevision();
            if (texture != null) {
                image = texture.getImage();
                if (image != null) {
                    inputChanges.addResource(image);
                }
                value = texture;
                min = texture.getMinFilter();
                mag = texture.getMagFilter();
                s = texture.getWrap(Texture.WrapAxis.S);
                t = texture.getWrap(Texture.WrapAxis.T);
                r = texture.getType() == Texture.Type.ThreeDimensional || texture.getType() == Texture.Type.CubeMap
                        ? texture.getWrap(Texture.WrapAxis.R) : null;
                compare = texture.getShadowCompareMode();
                anisotropy = texture.getAnisotropicFilter();
            } else {
                value = original == null ? null : new RGIShaderBindings.Value(source.getName(), source.getVarType(), original).value;
                image = null;
                min = null;
                mag = null;
                s = null;
                t = null;
                r = null;
                compare = null;
                anisotropy = 0;
            }
            array = value != null && value.getClass().isArray();
            changes.addListener(invalidated);
            if (textureChanges != null) {
                textureChanges.addListener(invalidated);
            }
        }

        void watchBinding(com.jme3.util.ChangeTracker tracker) {
            bindingChanges = tracker;
            tracker.addListener(invalidated);
        }

        private void invalidate() {
            inputChanges.invalidate();
        }

        void close() {
            changes.removeListener(invalidated);
            if (textureChanges != null) {
                textureChanges.removeListener(invalidated);
            }
            if (bindingChanges != null) {
                bindingChanges.removeListener(invalidated);
            }
        }

        private void adoptSource(MatParam current) {
            if (current != source) {
                // Scoped bindings may restore an equivalent new MatParam. Follow
                // that live source, otherwise every subsequent draw rechecks it.
                changes.removeListener(invalidated);
                source = current;
                changes = current.getChangeTracker();
                changes.addListener(invalidated);
            }
        }

        boolean matches(MatParam current) {
            return matches(current, false);
        }

        boolean matches(MatParam current, boolean allowReplacement) {
            if (source == current && changes.getRevision() == valueRevision
                    && (texture == null || textureChanges != null
                    && textureChanges.getRevision() == textureRevision)) {
                return true;
            }
            if (current == null || (!allowReplacement && source != current)
                    || current.getClass() != source.getClass()
                    || current.getVarType() != type || !name.equals(current.getName())) {
                return false;
            }
            if (texture == null) {
                Object next = current.getValue();
                boolean same = array ? Objects.deepEquals(value, next) : Objects.equals(value, next);
                if (same) {
                    adoptSource(current);
                    valueRevision = changes.getRevision();
                }
                return same;
            }
            boolean same = current.getValue() == texture && texture.getImage() == image
                    && texture.getMinFilter() == min && texture.getMagFilter() == mag
                    && texture.getWrap(Texture.WrapAxis.S) == s && texture.getWrap(Texture.WrapAxis.T) == t
                    && (r == null || texture.getWrap(Texture.WrapAxis.R) == r)
                    && texture.getShadowCompareMode() == compare && texture.getAnisotropicFilter() == anisotropy;
            if (same) {
                adoptSource(current);
                valueRevision = changes.getRevision();
                textureRevision = textureChanges == null ? 0 : textureChanges.getRevision();
            }
            return same;
        }
    }
}
