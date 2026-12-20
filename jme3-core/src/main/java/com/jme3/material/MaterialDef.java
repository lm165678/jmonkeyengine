/*
 * Copyright (c) 2009-2019 jMonkeyEngine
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
import com.jme3.shader.VarType;
import com.jme3.texture.image.ColorSpace;

import java.util.*;
import java.util.logging.Level;
import java.util.logging.Logger;
import com.jme3.texture.Texture;

/**
 * Describes a J3MD (Material definition).
 * 
 * @author Kirill Vainer
 */
public class MaterialDef{

    private static final Logger logger = Logger.getLogger(MaterialDef.class.getName());

    private String name;
    private String assetName;
    private int shadingId;
    private String deferredLightingShader;
    private boolean gBufferWorldNormal;
    private AssetManager assetManager;

    private Map<String, List<TechniqueDef>> techniques;
    private Map<String, MatParam> matParams;
    private boolean deformationVelocity;

    // Shared by all Material instances. No global cache keyed by asset paths:
    // two asset managers or a reloaded J3MD can have different declarations.
    private int renderParameters;
    private static final int GI_ENABLED = 1 << 3;
    private static final int GI_PAYLOAD = 1 << 4;
    private static final int GI_DIRECT = 1 << 5;
    private static final int GI_LIGHTMAP = 1 << 6;
    private static final int GI_ATLAS_INSET = 1 << 7;
    private boolean builtInLighting;
    private int techniqueCount;
    private List<TechniqueDef> forwardTechniques;
    private List<TechniqueDef> gBufferTechniques;

    /**
     * Serialization only. Do not use.
     */
    protected MaterialDef(){
    }
    
    /**
     * Creates a new material definition with the given name.
     * 
     * @param assetManager The asset manager to use to load shaders
     * @param name The debug name of the material definition
     */
    public MaterialDef(AssetManager assetManager, String name){
        this.assetManager = assetManager;
        this.name = name;
        techniques = new HashMap<String, List<TechniqueDef>>();
        matParams = new HashMap<String, MatParam>();
        logger.log(Level.FINE, "Loaded material definition: {0}", name);
    }

    /**
     * Returns the asset key name of the asset from which this material 
     * definition was loaded.
     * 
     * @return Asset key name of the j3md file 
     */
    public String getAssetName() {
        return assetName;
    }

    /**
     * Returns the deferred shading model identifier. Zero opts out of deferred
     * shading, preserving the existing forward rendering path.
     * @return shading model identifier, or zero for forward rendering
     */
    public int getShadingModelId() { return shadingId; }

    /** @return custom deferred-lighting GLSL asset path, or null for built-in/manual models */
    public String getDeferredLightingShader() { return deferredLightingShader; }

    /**
     * Whether a custom deferred model explicitly provides signed unit world
     * normals in gbuffer1.xyz. All of its GBuffer variants must agree.
     * @return true for the opt-in world normal layout
     */
    public boolean hasGBufferWorldNormal() {
        return gBufferWorldNormal;
    }

    /**
     * Declares the custom model's normal layout before the material is used.
     * Prefer the material-level J3MD declaration below. Omit it (default) or
     * set false to retain the geometry normal pass for custom layouts.
     * <pre>{@code
     * // 第一步：在自定义材质的 MaterialDef 顶层声明法线布局。
     * GBufferNormal WorldSpace
     * // 第二步：在 GBuffer 片元着色器导入 Deferred/CustomGBuffer.glsllib，
     * // 在 writeGBuffer(...) 之后调用 writeGBufferWorldNormal(worldNormal)。
     * // 节点材质直接使用 GBufferWorldNormal 输出节点。
     * // 第三步：在渲染线程启用 filters.setUseDeferredNormals(true)。
     * }</pre>
     * @param enabled whether every variant writes this layout
     */
    public void setGBufferWorldNormal(boolean enabled) {
        gBufferWorldNormal = enabled;
    }

    /**
     * Declares a material-owned custom lighting model. Applications normally set
     * this in .j3md rather than loading GLSL or registering IDs themselves:
     * <pre>{@code
     * MaterialDef MyMaterial {
     *     DeferredLightingShader Materials/MyMaterial/Lighting.frag
     *     // MaterialParameters, default Technique and Technique GBuffer ...
     * }
     * }</pre>
     * The preferred source entry is {@code vec4 deferredSurfaceShading()}.
     * It reads raw records with getGBuffer0() through getGBuffer4(), decodes its own
     * attributes, evaluates its lights and returns final RGB/opacity. getShadingId()
     * reads the only shared header (gbuffer0.a); all other color channels belong
     * to the model. getWorldPosition(), getLightList() and getLight(list, entry,
     * position) provide common geometry/light access without imposing a layout.
     * A custom GBuffer technique uses writeGBuffer(record0, ..., record4, id)
     * from DeferredSurface.glsllib and must match the lighting decoder.
     * The engine loads the function lazily and binds a registry-local ID. Omit
     * ShadingId for automatic assignment, or use an explicit custom ID 4..65535.
     * IDs 1..3 cannot be combined with this property. The older per-light
     * deferredLighting(...) entry is still supported with its legacy record3
     * ambient/opacity convention; use the full-surface entry for independent layouts.
     * Automatic IDs are runtime details: do not persist or compare them across
     * registries. The definition's getShadingId stays zero for automatic models;
     * the resolved ID is supplied to the GBuffer as DeferredShadingId.
     * Provide compatible GBuffer and default Forward techniques; this declaration
     * does not synthesize those shaders. Use unique names for extra GLSL helpers.
     * @param assetPath GLSL asset path, or null to remove the custom declaration
     */
    public void setDeferredLightingShader(String assetPath) {
        if (assetPath != null && (assetPath.trim().isEmpty() || assetPath.indexOf('\n') >= 0
                || assetPath.indexOf('\r') >= 0)) throw new IllegalArgumentException("Invalid lighting asset path");
        deferredLightingShader = assetPath;
        updateBuiltInLighting();
    }

    /**
     * Alias for setShadingId, for example {@code definition.setShadingModelId(7)}.
     * @param id model identifier in the unsigned 16-bit range
     * @see #setShadingId(int)
     */
    public void setShadingModelId(int id) { setShadingId(id); }

    public void setShadingModel(ShadingModel model) { setShadingId(model.getId()); }

    public int getShadingId() {
        return shadingId;
    }

    /**
     * Selects a deferred shading model. The renderer must also recognize the
     * identifier and the material must provide a compatible G-buffer technique.
     * Prefer declaring {@code ShadingId 7} (or {@code ShadingModelId 7}) inside
     * the MaterialDef block of a .j3md asset. For programmatically constructed
     * definitions, use {@code definition.setShadingId(7)} before rendering.
     * IDs 1..3 select Lighting, PBRLighting and Unshaded; custom IDs 4..65535 need
     * registration through RenderManager.registerDeferredShadingModel.
     * Keep a default Forward technique as well as the GBuffer technique.
     * A MaterialDef can be shared by several materials: changing its ID affects
     * all of them, not just one material instance. This setter does not create
     * shader techniques or convert their surface layout.
     * @param shadingId identifier in the unsigned 16-bit range; zero opts out
     */
    public void setShadingId(int shadingId) {
        if (shadingId < 0 || shadingId > 65535) {
            throw new IllegalArgumentException("ShadingId must be between 0 and 65535");
        }
        this.shadingId = shadingId;
        updateBuiltInLighting();
    }

    private void updateBuiltInLighting() {
        builtInLighting = deferredLightingShader == null
                && (shadingId == ShadingModel.Lighting.getId() || shadingId == ShadingModel.PBRLighting.getId());
    }

    private void recordRenderParameter(String name, VarType type) {
        int flag;
        VarType required;
        switch (name) {
            case MaterialParams.FORWARD_SDF_GI:
                flag = TechniqueDef.FORWARD_SDF_GI;
                required = VarType.Boolean;
                break;
            case MaterialParams.DEFERRED_SDF_GI:
                flag = TechniqueDef.DEFERRED_SDF_GI;
                required = VarType.Boolean;
                break;
            case "GiStaticLightmap":
                flag = GI_LIGHTMAP;
                required = VarType.Texture2D;
                break;
            case "GiLightmapAtlasInset":
                flag = GI_ATLAS_INSET;
                required = VarType.Float;
                break;
            // Preserve the renderer's presence-only tests for older definitions.
            case "GiEnabled":
                renderParameters |= GI_ENABLED;
                return;
            case MaterialParams.DEFERRED_GI_PAYLOAD:
                renderParameters |= GI_PAYLOAD;
                return;
            case "GiBakedDirect":
                renderParameters |= GI_DIRECT;
                return;
            default:
                return;
        }
        if (type == required) {
            renderParameters |= flag;
        } else {
            renderParameters &= ~flag;
        }
    }

    /**
     * Declared rendering capabilities, independent of device limits and resident textures.
     * <pre>{@code
     * // 第一步：通过 AssetManager 加载材质，定义在加载时记录参数和技术。
     * Material material = new Material(assets, "Common/MatDefs/Light/PBRLighting.j3md");
     * // 第二步：在渲染线程读取共享定义的能力。未声明对应参数或技术时返回 false。
     * MaterialDef definition = material.getMaterialDef();
     * boolean deferred = definition.hasGBufferTechnique();
     * boolean volume = definition.supportsProbeGi();
     * boolean payload = definition.hasDeferredGiPayload();
     * boolean atlas = definition.supportsProbeLightmapAtlas();
     * boolean direct = definition.supportsBakedDirect();
     * // 第三步：切换材质时直接使用新定义。切回原材质即可复用缓存。
     * geometry.setMaterial(material);
     * }</pre>
     * @return whether a GBuffer technique has been registered
     */
    public boolean hasGBufferTechnique() {
        refreshRemovedTechniques();
        return gBufferTechniques != null;
    }

    /** @return whether the material declares the GiEnabled switch */
    public boolean supportsProbeGi() {
        return (renderParameters & GI_ENABLED) != 0;
    }

    /** @return whether the writer declares the deferred probe payload */
    public boolean hasDeferredGiPayload() {
        return (renderParameters & GI_PAYLOAD) != 0;
    }

    /** @return whether both typed parameters of a two-band probe atlas are present */
    public boolean supportsProbeLightmapAtlas() {
        return (renderParameters & (GI_LIGHTMAP | GI_ATLAS_INSET)) == (GI_LIGHTMAP | GI_ATLAS_INSET);
    }

    /** @return whether a direct lightmap binding is declared */
    public boolean supportsBakedDirect() {
        return (renderParameters & GI_DIRECT) != 0;
    }

    /**
     * Tests the static RayFlux contract of this shared definition. Parameter
     * types and define mappings are recorded during registration, including
     * negative results. Custom receivers use the first technique as before.
     * No geometry, viewport, probe or lightmap state is cached here.
     * <pre>{@code
     * // 第一步：加载材质时自动记录能力。共享同一个定义的实例无需逐物体注册。
     * Material material = new Material(assets, "Common/MatDefs/Light/PBRLighting.j3md");
     * // 第二步：在渲染线程查看两条路径的支持情况。未声明时返回 false。
     * boolean forward = material.getMaterialDef().supportsSdfGi(false);
     * boolean deferred = material.getMaterialDef().supportsSdfGi(true);
     * // 第三步：替换或热重载后使用新材质的定义。恢复原材质也会恢复原能力。
     * geometry.setMaterial(material);
     * }</pre>
     * @param deferred true for the GBuffer writer, false for Forward
     * @return whether this definition can opt in to the requested path
     */
    public boolean supportsSdfGi(boolean deferred) {
        int flag = deferred ? TechniqueDef.DEFERRED_SDF_GI : TechniqueDef.FORWARD_SDF_GI;
        if ((renderParameters & flag) == 0) {
            return false;
        }
        if (builtInLighting) {
            return true;
        }
        refreshRemovedTechniques();
        return mapsGiDefine(deferred ? gBufferTechniques : forwardTechniques, flag);
    }

    /**
     * Tests the cached one-band direct-lightmap mapping on the GBuffer writer.
     * For example, {@code material.getMaterialDef().supportsDeferredBakedDirect()}
     * is false without that mapping, so the renderer keeps the Forward fallback.
     * Registration and material replacement follow {@link #supportsSdfGi(boolean)}.
     * @return true if the first GBuffer technique maps GiBakedDirect
     */
    public boolean supportsDeferredBakedDirect() {
        refreshRemovedTechniques();
        return mapsGiDefine(gBufferTechniques, TechniqueDef.BAKED_DIRECT_LIGHTMAP);
    }

    // getTechniqueDefsNames() exposes a live key set, which permits removal.
    private void refreshRemovedTechniques() {
        if (techniques.size() != techniqueCount) {
            forwardTechniques = techniques.get(TechniqueDef.DEFAULT_TECHNIQUE_NAME);
            gBufferTechniques = techniques.get(TechniqueDef.G_BUFFER);
            techniqueCount = techniques.size();
        }
    }

    private static boolean mapsGiDefine(List<TechniqueDef> variants, int flag) {
        return variants != null && !variants.isEmpty() && variants.get(0).mapsGiDefine(flag);
    }

    /**
     * Set the asset key name. 
     * 
     * @param assetName the asset key name
     */
    public void setAssetName(String assetName) {
        this.assetName = assetName;
    }

    /**
     * Returns the AssetManager passed in the constructor.
     * 
     * @return the AssetManager passed in the constructor.
     */
    public AssetManager getAssetManager(){
        return assetManager;
    }

    /**
     * The debug name of the material definition.
     * 
     * @return debug name of the material definition.
     */
    public String getName(){
        return name;
    }

    /**
     * Adds a new material parameter.
     * 
     * @param type Type of the parameter
     * @param name Name of the parameter
     * @param value Default value of the parameter
     */
    public void addMaterialParam(VarType type, String name, Object value) {
        matParams.put(name, new MatParam(type, name, value));
        recordRenderParameter(name, type);
    }
    
    /**
     * Adds a new material parameter.
     * 
     * @param type Type of the parameter
     * @param name Name of the parameter
     * @param colorSpace the color space of the texture required by this texture param
     * @param value Default value of the parameter
     * @see ColorSpace
     */
    public void addMaterialParamTexture(VarType type, String name, ColorSpace colorSpace,Texture value) {
        matParams.put(name, new MatParamTexture(type, name, value, colorSpace));
        recordRenderParameter(name, type);
    }
    
    /**
     * Returns the material parameter with the given name.
     * 
     * @param name The name of the parameter to retrieve
     * 
     * @return The material parameter, or null if it does not exist.
     */
    public MatParam getMaterialParam(String name){
        return matParams.get(name);
    }
    
    /**
     * Returns a collection of all material parameters declared in this
     * material definition.
     * <p>
     * Modifying the material parameters or the collection will lead
     * to undefined results.
     * 
     * @return All material parameters declared in this definition.
     */
    public Collection<MatParam> getMaterialParams(){
        return matParams.values();
    }

    /**
     * Adds a new technique definition to this material definition.
     *
     * @param technique The technique definition to add.
     */
    public void addTechniqueDef(TechniqueDef technique) {
        if ("DeformationVelocity".equals(technique.getName())) {
            deformationVelocity = true;
        }
        List<TechniqueDef> list = techniques.get(technique.getName());
        if (list == null) {
            list = new ArrayList<>();
            techniques.put(technique.getName(), list);
        }
        list.add(technique);
        // Keep list references so replacements of the first variant stay visible.
        techniqueCount = techniques.size();
        forwardTechniques = techniques.get(TechniqueDef.DEFAULT_TECHNIQUE_NAME);
        gBufferTechniques = techniques.get(TechniqueDef.G_BUFFER);
    }

    /**
     * Whether this definition owns an independent vertex-deformation velocity pass.
     * Ordinary materials take the cached false path without a technique-map lookup.
     * 第一步：在独立 J3MD 中声明 DeformationVelocity 技术，复用颜色绘制的顶点变形。
     * 第二步：输出当前减上一帧的未抖动 UV、上一帧设备深度及历史有效标记。
     * 第三步：正常启用 TemporalAAFilter；时序管线自动绑定当前/前帧矩阵。
     * The optional technique must honor the same alpha coverage and deformation
     * clock as the main pass. Existing definitions require no changes.
     * @return true if the optional technique is declared and has not been removed
     */
    public boolean hasDeformationVelocity() {
        return deformationVelocity && techniques.containsKey("DeformationVelocity");
    }

    /**
     * Returns technique definitions with the given name.
       * 
     * @param name The name of the technique definitions to find
       * 
     * @return The technique definitions, or null if cannot be found.
     */
    public List<TechniqueDef> getTechniqueDefs(String name) {
        return techniques.get(name);
    }

    /**
     *
     * @return the list of all the technique definitions names.
     */
    public Collection<String> getTechniqueDefsNames(){
        return techniques.keySet();
    }

}
