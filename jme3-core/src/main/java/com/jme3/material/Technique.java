/*
 * Copyright (c) 2009-2024 jMonkeyEngine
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
package com.jme3.material;

import com.jme3.asset.AssetManager;
import com.jme3.light.LightList;
import com.jme3.material.Material.BindUnits;
import com.jme3.material.TechniqueDef.LightMode;
import com.jme3.material.logic.TechniqueDefLogic;
import com.jme3.material.logic.DefaultTechniqueDefLogic;
import com.jme3.material.logic.DeferredSurfaceLightingLogic;
import com.jme3.material.logic.MultiPassLightingLogic;
import com.jme3.material.logic.SinglePassAndImageBasedLightingLogic;
import com.jme3.material.logic.SinglePassLightingLogic;
import com.jme3.material.logic.StaticPassLightingLogic;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mobility;
import com.jme3.shader.DefineList;
import com.jme3.shader.Shader;
import com.jme3.shader.Uniform;
import com.jme3.shader.VarType;
import com.jme3.util.ListMap;
import com.jme3.util.SafeArrayList;
import java.util.EnumSet;

/**
 * Represents a technique instance.
 */
public final class Technique {

    private final TechniqueDef def;
    private final Material owner;
    private final DefineList paramDefines;
    private final DefineList dynamicDefines;
    private long defineBindings = -1;
    private long defineInputs;
    private int defineCount;
    private PassInputs passInputs;
    private final boolean terrainDetailMaterial;
    private final Integer terrainDetailDefineId;
    private final Integer terrainTileScaleDefineId;
    private final Integer terrainRoughnessFloorDefineId;
    private final Integer giSpecularOcclusionDefineId;
    private final Integer giSpecularOcclusionStrengthDefineId;
    private final Integer giSpecularOcclusionLuminanceDefineId;
    private final Integer giSpecularOcclusionRoughnessDefineId;
    private final boolean giSpecularGBuffer;
    private final boolean staticProbeGi;
    private final Integer probeGiDefineId;
    private final Integer giEnvironmentSpecularDefineId;
    private final Integer volumetricFogBlendDefineId;
    private final Integer forwardSdfGiDefineId;
    private final Integer normalVarianceId;
    private final Integer screenDefineId;
    private final Integer sdfGiFeaturesId;
    private final Integer environmentDefine;
    private final Integer bakedShadowDefine;
    private final Integer tiledShadowDefine;
    private final Integer directDefine;

    /**
     * Creates a new technique instance that implements the given
     * technique definition.
     * 
     * @param owner The material that will own this technique
     * @param def The technique definition being implemented.
     */
    public Technique(Material owner, TechniqueDef def) {
        this.owner = owner;
        this.def = def;
        this.paramDefines = def.createDefineList();
        this.dynamicDefines = def.createDefineList();
        this.terrainDetailMaterial = owner.getMaterialDef().getMaterialParam("TerrainDetailPreservation") != null;
        this.terrainDetailDefineId = def.getShaderParamDefineId("TerrainDetailPreservation");
        this.terrainTileScaleDefineId = def.getShaderParamDefineId("TerrainSceneTileScale");
        this.terrainRoughnessFloorDefineId = def.getShaderParamDefineId("TerrainSceneRoughnessFloor");
        this.giSpecularOcclusionDefineId = def.getShaderParamDefineId("GiSpecularOcclusion");
        this.giSpecularOcclusionStrengthDefineId = def.getShaderParamDefineId("GiSpecularOcclusionStrength");
        this.giSpecularOcclusionLuminanceDefineId = def.getShaderParamDefineId("GiSpecularOcclusionLuminance");
        this.giSpecularOcclusionRoughnessDefineId = def.getShaderParamDefineId("GiSpecularOcclusionRoughness");
        this.giSpecularGBuffer = TechniqueDef.G_BUFFER.equals(def.getName()) && giSpecularOcclusionDefineId != null;
        MatParam bounce = owner.getMaterialDef().getMaterialParam("GiBakeBounce");
        MatParam enabled = owner.getMaterialDef().getMaterialParam("GiEnabled");
        this.staticProbeGi = "GI_PROBES".equals(def.getShaderParamDefine("GiIrradiance"))
                && bounce != null && bounce.getVarType() == VarType.Boolean
                && enabled != null && enabled.getVarType() == VarType.Boolean
                && def.getClass() == TechniqueDef.class;
        this.probeGiDefineId = def.getShaderParamDefineId("GiIrradiance");
        this.giEnvironmentSpecularDefineId = def.getShaderParamDefineId("GiEnvironmentSpecular");
        this.volumetricFogBlendDefineId = def.getShaderParamDefineId("VolumetricFogBlend");
        this.sdfGiFeaturesId = def.getShaderParamDefineId("SdfGiFeatures");
        normalVarianceId = def.getShaderParamDefineId("NormalVariance");
        screenDefineId = def.getShaderParamDefineId("ForwardScreen");
        this.forwardSdfGiDefineId = def.getShaderParamDefineId(MaterialParams.FORWARD_SDF_GI);
        this.environmentDefine = def.getShaderParamDefineId("EnvironmentLighting");
        this.tiledShadowDefine = def.getShaderParamDefineId("TileBasedShadows");
        this.bakedShadowDefine = def.getShaderParamDefineId("BakedDirectionalShadows");
        this.directDefine = def.getShaderParamDefineId("GiBakedDirect");
    }

    /**
     * Returns the technique definition that is implemented by this technique
     * instance. 
     * 
     * @return the technique definition that is implemented by this technique
     * instance. 
     */
    public TechniqueDef getDef() {
        return def;
    }

    /**
     * Called by the material to tell the technique a parameter was modified.
     * Specify <code>null</code> for value if the param is to be cleared.
     */
    final void notifyParamChanged(String paramName, VarType type, Object value) {
        Integer defineId = def.getShaderParamDefineId(paramName);

        if (defineId == null || defineId.equals(volumetricFogBlendDefineId) || defineId.equals(forwardSdfGiDefineId)
                || defineId.equals(sdfGiFeaturesId)) {
            return;
        }

        if (giSpecularGBuffer && (defineId.equals(giSpecularOcclusionDefineId)
                || defineId.equals(giSpecularOcclusionStrengthDefineId)
                || defineId.equals(giSpecularOcclusionLuminanceDefineId)
                || defineId.equals(giSpecularOcclusionRoughnessDefineId))) {
            // These appended GBuffer defines are viewport policy, not sort keys.
            // Ignoring authored tuning here preserves the pre-feature sort hash.
            return;
        }
        paramDefines.set(defineId, type, value);
    }
    
    /**
     * Called by the material to tell the technique that it has been made
     * current.
     * The technique updates dynamic defines based on the
     * currently set material parameters.
     */
    final void notifyTechniqueSwitched() {
        notifyTechniqueSwitched(false);
    }

    void notifyTechniqueSwitched(boolean passSwitch) {
        ListMap<String, MatParam> paramMap = owner.getParamsMap();
        // Depth, GBuffer and shadow draws switch techniques per geometry.
        // Each technique retains its own defines. Track value edits as well as
        // map replacements; foreign parameters cannot publish through owner.
        long bindings = passSwitch ? paramMap.getBindingRevision() : -1;
        long inputs = passSwitch ? owner.getInputChangeTracker().getRevision() : -1;
        if (bindings >= 0 && bindings == defineBindings && inputs == defineInputs
                && paramMap.size() == defineCount) {
            return;
        }
        paramDefines.clear();
        for (int i = 0; i < paramMap.size(); i++) {
            MatParam param = paramMap.getValue(i);
            if (bindings >= 0 && !param.isOwnedBy(owner)) {
                bindings = -1;
            }
            notifyParamChanged(param.getName(), param.getVarType(), param.getValue());
        }
        if (passSwitch) {
            defineBindings = bindings;
            defineInputs = inputs;
            defineCount = paramMap.size();
        }
    }

    // Keep the original order of all resource bindings. Only omit ordinary
    // uniforms absent from both expanded stages of a standard geometry pass.
    // Custom logic can consume undeclared uniforms on the CPU.
    MatParam[] passParameters(Shader shader) {
        if (defineBindings < 0 || !Material.isGeometryPass(def.getName()) || shader.getSources().size() != 2) {
            return null;
        }
        TechniqueDefLogic logic = def.getLogic();
        if (logic == null || (logic.getClass() != DefaultTechniqueDefLogic.class
                && !(logic instanceof DeferredSurfaceLightingLogic))) {
            return null;
        }
        ListMap<String, MatParam> params = owner.getParamsMap();
        long revision = params.getBindingRevision();
        if (revision != defineBindings || params.size() != defineCount) {
            return null;
        }
        if (passInputs == null || !passInputs.matches(shader, revision, params.size())) {
            passInputs = new PassInputs(shader, revision, params);
        }
        return passInputs.parameters;
    }

    // Keep destination lookups independent of the current material values.
    Uniform[] passUniforms(Shader shader) {
        ListMap<String, Uniform> map = shader.getUniformMap();
        long revision = map.getBindingRevision();
        if (revision < 0) {
            return null;
        }
        if (passInputs.map != map || passInputs.revision != revision || passInputs.size != map.size()) {
            MatParam[] parameters = passInputs.parameters;
            if (passInputs.uniforms == null) {
                passInputs.uniforms = new Uniform[parameters.length];
            }
            for (int i = 0; i < parameters.length; i++) {
                passInputs.uniforms[i] = map.get(parameters[i].getPrefixedName());
            }
            passInputs.map = map;
            passInputs.revision = revision;
            passInputs.size = map.size();
        }
        return passInputs.uniforms;
    }

    // Large terrain materials can span hundreds of scalar defaults per patch.
    // Pack only immutable values from tracked parameters. Overrides still win
    // per draw and mutable inputs and resources stay on the live path.
    TerrainScalars terrainScalars() {
        if (!terrainDetailMaterial || !TechniqueDef.G_BUFFER.equals(def.getName())) {
            return null;
        }
        long revision = owner.getInputChangeTracker().getRevision();
        if (passInputs.scalars == null || passInputs.scalars.revision != revision) {
            MatParam[] parameters = passInputs.parameters;
            if (passInputs.scalars == null) {
                passInputs.scalars = new TerrainScalars(parameters.length);
            }
            for (int i = 0; i < parameters.length; i++) {
                MatParam param = parameters[i];
                VarType type = param.getVarType();
                if (param.getClass() == MatParam.class && (type == VarType.Float
                        || type == VarType.Int || type == VarType.Boolean)) {
                    passInputs.scalars.values[i] = param.getValue();
                    passInputs.scalars.types[i] = type;
                }
            }
            passInputs.scalars.revision = revision;
        }
        return passInputs.scalars;
    }

    static final class TerrainScalars {
        final Object[] values;
        final VarType[] types;
        long revision;

        TerrainScalars(int size) {
            values = new Object[size];
            types = new VarType[size];
        }
    }

    private static final class PassInputs {
        final long bindings;
        ListMap<String, Uniform> map;
        long revision;
        int size;
        Uniform[] uniforms;
        TerrainScalars scalars;
        final int count;
        final String[] stages = new String[4];
        final MatParam[] parameters;

        PassInputs(Shader shader, long revision, ListMap<String, MatParam> params) {
            this.bindings = revision;
            count = params.size();
            int index = 0;
            for (Shader.ShaderSource stage : shader.getSources()) {
                stages[index++] = stage.getSource();
                stages[index++] = stage.getDefines();
            }
            String code = String.join("\n", stages);
            // The preprocessor could construct a name absent in the source text.
            if (code.contains("##") || code.contains("#include") || code.contains("\\\n")
                    || code.contains("\\\r")) {
                parameters = null;
                return;
            }
            MatParam[] selected = new MatParam[count];
            int used = 0;
            for (int i = 0; i < count; i++) {
                MatParam param = params.getValue(i);
                VarType type = param.getVarType();
                if (type.isTextureType() || type.isImageType() || type == VarType.UniformBufferObject
                        || type == VarType.ShaderStorageBufferObject || code.contains(param.getPrefixedName())) {
                    selected[used++] = param;
                }
            }
            parameters = java.util.Arrays.copyOf(selected, used);
        }

        boolean matches(Shader shader, long bindings, int size) {
            if (this.bindings != bindings || count != size) {
                return false;
            }
            int index = 0;
            for (Shader.ShaderSource stage : shader.getSources()) {
                if (stages[index++] != stage.getSource() || stages[index++] != stage.getDefines()) {
                    return false;
                }
            }
            return true;
        }
    }

    private void applyOverrides(DefineList defineList, SafeArrayList<MatParamOverride> overrides) {
        for (MatParamOverride override : overrides.getArray()) {
            if (!override.isEnabled()) {
                continue;
            }
            Integer defineId = def.getShaderParamDefineId(override.name);
            if (defineId != null && !defineId.equals(volumetricFogBlendDefineId) && !defineId.equals(forwardSdfGiDefineId)
                    && !defineId.equals(sdfGiFeaturesId)) {
                if (def.getDefineIdType(defineId) == override.type) {
                    defineList.set(defineId, override.type, override.value);
                }
            }
        }
    }

    /**
     * Called by the material to determine which shader to use for rendering.
     * 
     * The {@link TechniqueDefLogic} is used to determine the shader to use
     * based on the {@link LightMode}.
     * 
     * @param renderManager The render manager for which the shader is to be selected.
     * @param rendererCaps The renderer capabilities which the shader should support.
     * @return A compatible shader.
     */
    Shader makeCurrent(RenderManager renderManager, SafeArrayList<MatParamOverride> worldOverrides,
            SafeArrayList<MatParamOverride> forcedOverrides,
            LightList lights, EnumSet<Caps> rendererCaps) {
        return makeCurrent(renderManager, worldOverrides, forcedOverrides, lights, rendererCaps, null);
    }

    // Geometry is supplied only for real draws/preloads, not generic technique queries.
    Shader makeCurrent(RenderManager renderManager, SafeArrayList<MatParamOverride> worldOverrides,
            SafeArrayList<MatParamOverride> forcedOverrides,
            LightList lights, EnumSet<Caps> rendererCaps, Geometry geometry) {
        return makeCurrent(renderManager, worldOverrides, forcedOverrides, lights,
                rendererCaps, geometry, null);
    }

    Shader makeCurrent(RenderManager renderManager, SafeArrayList<MatParamOverride> worldOverrides,
            SafeArrayList<MatParamOverride> forcedOverrides,
            LightList lights, EnumSet<Caps> rendererCaps, Geometry geometry, RenderState.BlendMode blendMode) {
        TechniqueDefLogic logic = def.getLogic();
        AssetManager assetManager = owner.getMaterialDef().getAssetManager();

        dynamicDefines.clear();
        dynamicDefines.setAll(paramDefines);
        boolean giSpecularEnabled = giSpecularOcclusionDefineId != null
                && renderManager.isGiSpecularOcclusionEnabled();
        if (giSpecularGBuffer && giSpecularEnabled) {
            if (giSpecularOcclusionStrengthDefineId != null) {
                dynamicDefines.set(giSpecularOcclusionStrengthDefineId, VarType.Float,
                        owner.getParamValue("GiSpecularOcclusionStrength"));
            }
            if (giSpecularOcclusionLuminanceDefineId != null) {
                dynamicDefines.set(giSpecularOcclusionLuminanceDefineId, VarType.Float,
                        owner.getParamValue("GiSpecularOcclusionLuminance"));
            }
        }

        if (worldOverrides != null) {
            applyOverrides(dynamicDefines, worldOverrides);
        }
        if (forcedOverrides != null) {
            applyOverrides(dynamicDefines, forcedOverrides);
        }
        if (volumetricFogBlendDefineId != null && blendMode != null
                && renderManager.hasTransparentVolumetricFog()) {
            int fogBlend = volumetricFogBlend(blendMode);
            if (fogBlend != 0) {
                dynamicDefines.set(volumetricFogBlendDefineId, VarType.Int, fogBlend);
            }
        }
        if (giEnvironmentSpecularDefineId != null) {
            dynamicDefines.set(giEnvironmentSpecularDefineId,
                    com.jme3.environment.gi.GiEnvironmentSpecular.enabled(geometry, renderManager));
        }
        if (normalVarianceId != null) {
            MatParamTexture param = owner.getTextureParam("NormalMap");
            var image = param == null ? null : param.getTextureValue().getImage();
            boolean virtualNormal = owner.getParam("VtNormalMap") != null
                    && Boolean.TRUE.equals(owner.getParamValue("NormalVariance"));
            dynamicDefines.set(normalVarianceId, virtualNormal || (image != null && image.hasNormalVariance()));
        }
        if (screenDefineId != null) {
            dynamicDefines.unset(screenDefineId);
            if (geometry != null) {
                int mode = com.jme3.renderer.deferred.ForwardScreen.mode(renderManager, geometry, lights);
                if (mode != 0) {
                    dynamicDefines.set(screenDefineId, mode);
                }
            }
        }
        if (forwardSdfGiDefineId != null && geometry != null) {
            var field = renderManager.getForwardSdfGi();
            if (field != null && field.acceptsForward(geometry, renderManager, lights)) {
                dynamicDefines.set(forwardSdfGiDefineId, true);
                if (sdfGiFeaturesId != null && field.features() != 0) {
                    dynamicDefines.set(sdfGiFeaturesId, field.features());
                }
            }
        }

        if (giSpecularOcclusionDefineId != null) {
            // The viewport selects a variant without editing source materials or
            // invalidating GPU Scene batches. Capture views keep their own policy.
            dynamicDefines.set(giSpecularOcclusionDefineId, giSpecularEnabled);
            if (giSpecularEnabled && giSpecularOcclusionRoughnessDefineId != null) {
                dynamicDefines.set(giSpecularOcclusionRoughnessDefineId, true);
            } else if (giSpecularGBuffer) {
                // Authored values and overrides must not create disabled variants.
                if (giSpecularOcclusionStrengthDefineId != null) {
                    dynamicDefines.unset(giSpecularOcclusionStrengthDefineId);
                }
                if (giSpecularOcclusionLuminanceDefineId != null) {
                    dynamicDefines.unset(giSpecularOcclusionLuminanceDefineId);
                }
                if (giSpecularOcclusionRoughnessDefineId != null) {
                    dynamicDefines.unset(giSpecularOcclusionRoughnessDefineId);
                }
            }
        }

        if (terrainDetailDefineId != null) {
            Boolean terrainPolicy = renderManager.getTerrainDetailOverride();
            if (terrainPolicy != null) {
                dynamicDefines.set(terrainDetailDefineId, terrainPolicy.booleanValue());
                if (terrainPolicy.booleanValue()) {
                    if (terrainTileScaleDefineId != null) {
                        dynamicDefines.set(terrainTileScaleDefineId, renderManager.getTerrainDetailTileScale());
                    }
                    if (terrainRoughnessFloorDefineId != null) {
                        dynamicDefines.set(terrainRoughnessFloorDefineId, renderManager.getTerrainDetailRoughnessFloor());
                    }
                }
            }
        }
        if (environmentDefine != null && !com.jme3.environment.EnvironmentLighting.available(lights)) {
            dynamicDefines.set(environmentDefine, false);
        }
        if (tiledShadowDefine != null) {
            dynamicDefines.set(tiledShadowDefine, renderManager.hasTileBasedShadows());
        }
        if (bakedShadowDefine != null) {
            boolean bakedShadows = renderManager.hasBakedShadowRecords();
            dynamicDefines.set(bakedShadowDefine, bakedShadows);
        }
        if (directDefine != null && !renderManager.hasBakedDirectLighting()) {
            dynamicDefines.set(directDefine, false);
        }
        Shader shader = logic.makeCurrent(assetManager, renderManager, rendererCaps, lights, dynamicDefines);
        if (staticProbeGi && supportsStaticGiLogic(logic) && dynamicDefines.isSet(probeGiDefineId)
                && geometry != null && geometry.getMobility() == Mobility.Static
                && !usesGiBakeBounce(worldOverrides, forcedOverrides)) {
            return def.getStaticGiShader(shader);
        }
        return shader;
    }

    private static int volumetricFogBlend(RenderState.BlendMode blendMode) {
        switch (blendMode) {
            case Off:
            case Alpha:
            case AlphaSumA:
                return 1;
            case PremultAlpha:
                return 2;
            case Additive:
            case AlphaAdditive:
                return 3;
            default:
                return 0;
        }
    }

    static boolean supportsStaticGiLogic(TechniqueDefLogic logic) {
        // Custom logic may attach uniforms or private state to the Shader it
        // returns. Only built-in selectors that return definition-owned shaders
        // and initialize draw state later can use a derived shader safely.
        Class<?> type = logic.getClass();
        return type == DefaultTechniqueDefLogic.class
                || type == SinglePassAndImageBasedLightingLogic.class
                || type == SinglePassLightingLogic.class
                || type == MultiPassLightingLogic.class
                || type == StaticPassLightingLogic.class
                || type == DeferredSurfaceLightingLogic.class;
    }

    private boolean usesGiBakeBounce(SafeArrayList<MatParamOverride> worldOverrides,
            SafeArrayList<MatParamOverride> forcedOverrides) {
        Boolean bounce = Boolean.TRUE.equals(owner.getParamValue("GiBakeBounce"));
        bounce = giBakeBounceOverride(bounce, worldOverrides);
        bounce = giBakeBounceOverride(bounce, forcedOverrides);
        // Null overrides have legacy uniform-reset semantics. Keep the complete
        // shader when their effective transport mode cannot be proven false.
        return !Boolean.FALSE.equals(bounce);
    }

    private Boolean giBakeBounceOverride(Boolean bounce, SafeArrayList<MatParamOverride> overrides) {
        if (overrides != null) {
            for (MatParamOverride override : overrides.getArray()) {
                if (override.isEnabled() && override.getVarType() == VarType.Boolean
                        && "GiBakeBounce".equals(override.getName())) {
                    bounce = (Boolean) override.getValue();
                }
            }
        }
        return bounce;
    }
    
    /**
     * Render the technique according to its {@link TechniqueDefLogic}.
     * 
     * @param renderManager The render manager to perform the rendering against.
     * @param shader The shader that was selected in 
     * {@link #makeCurrent(RenderManager, SafeArrayList, SafeArrayList, LightList, EnumSet)}.
     * @param geometry The geometry to render
     * @param lights Lights which influence the geometry.
     * @param lastTexUnit the index of the most recently used texture unit
     */
    void render(RenderManager renderManager, Shader shader, Geometry geometry, LightList lights, BindUnits lastBindUnits) {
        if (volumetricFogBlendDefineId != null && dynamicDefines.isSet(volumetricFogBlendDefineId)) {
            // Optional surface samplers may still resolve to unit zero when
            // unbound. The 3D fog sampler must never alias a sampler2D there.
            lastBindUnits.textureUnit = renderManager.bindTransparentVolumetricFog(shader,
                    Math.max(1, lastBindUnits.textureUnit));
        }
        if (giEnvironmentSpecularDefineId != null && dynamicDefines.isSet(giEnvironmentSpecularDefineId)) {
            com.jme3.environment.gi.GiEnvironmentSpecular.bind(shader, geometry, renderManager);
        }
        if (screenDefineId != null && dynamicDefines.isSet(screenDefineId)) {
            lastBindUnits.textureUnit = com.jme3.renderer.deferred.ForwardScreen.bind(renderManager, shader,
                    lastBindUnits.textureUnit, dynamicDefines.getInt(screenDefineId));
        }
        if (usesForwardSdfGi()) {
            lastBindUnits.textureUnit = renderManager.getForwardSdfGi().bindForward(
                    renderManager.getRenderer(), shader, renderManager.getCurrentCamera(), lastBindUnits.textureUnit);
        }
        TechniqueDefLogic logic = def.getLogic();
        logic.render(renderManager, shader, geometry, lights, lastBindUnits);
    }
    
    boolean usesForwardSdfGi() {
        return forwardSdfGiDefineId != null && dynamicDefines.isSet(forwardSdfGiDefineId);
    }

    // Optional terrain detail samplers must not consume bindings in disabled variants.
    boolean omitsTerrainDetailTexture(String name) {
        return terrainDetailMaterial && (terrainDetailDefineId == null || !dynamicDefines.isSet(terrainDetailDefineId))
                && ("DetailTextureArray".equals(name) || name.startsWith("DetailMap_"));
    }

    /**
     * Get the {@link DefineList} for dynamic defines.
     * 
     * Dynamic defines are used to implement material parameter -- define
     * bindings as well as {@link TechniqueDefLogic} specific functionality.
     * 
     * @return all dynamic defines.
     */
    public DefineList getDynamicDefines() {
        return dynamicDefines;
    }
    
    /**
     * @return nothing.
     *
     * @deprecated Preset defines are precompiled into
     * {@link TechniqueDef#getShaderPrologue()}, whereas dynamic defines are
     * available via {@link #getDynamicDefines()}.
     */
    @Deprecated
    public DefineList getAllDefines() {
        throw new UnsupportedOperationException();
    }
    
    /**
     * Compute the sort ID. Similar to {@link Object#hashCode()} but used
     * for sorting geometries for rendering.
     * 
     * @return the sort ID for this technique instance.
     */
    public int getSortId() {
        int hash = 17;
        hash = hash * 23 + def.getSortId();
        hash = hash * 23 + paramDefines.hashCode();
        return hash;
    }
}
