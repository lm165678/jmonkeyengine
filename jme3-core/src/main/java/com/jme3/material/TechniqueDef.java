/*
 * Copyright (c) 2009-2023 jMonkeyEngine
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
import com.jme3.export.*;
import com.jme3.material.logic.TechniqueDefLogic;
import com.jme3.renderer.Caps;
import com.jme3.shader.*;
import com.jme3.shader.Shader.ShaderType;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.*;

/**
 * Describes a technique definition.
 *
 * @author Kirill Vainer
 */
public class TechniqueDef implements Savable, Cloneable {
    private transient long contentRevision;
    private transient com.jme3.util.ChangeTracker changes;
    private transient boolean drawLayoutExposed;
    private transient Map<Shader.ShaderType, String> shaderNamesView;
    private transient Map<Shader.ShaderType, String> shaderLanguagesView;
    private transient List<UniformBinding> worldBindingsView;

    /**
     * Runtime mutation generation for retained draw dependencies. Compare together
     * with this object's identity, on its rendering owner thread. Not serialized;
     * mutations of separately returned objects need their own dependency checks.
     * <pre>{@code
     * // 第一步：准备记录时保存对象身份和版本。
     * long preparedRevision = state.getContentRevision();
     * // 第二步：版本变化时重新准备；不以此代替 GPU 资源生命周期管理。
     * boolean rebuild = preparedRevision != state.getContentRevision();
     * }</pre>
     * @return generation advanced by mutation APIs; not a content hash
     */
    public long getContentRevision() {
        return contentRevision;
    }

    /**
     * Lazily observes changes for owner-thread retained rendering. Listeners must
     * only mark records dirty, and must be removed when those records retire.
     * Clones and deserialized instances do not inherit subscriptions. Reading the
     * state does not publish, and no tracker is allocated until this method is used.
     * <pre>{@code
     * // 第一步：在准备缓存时订阅一次。
     * var changes = source.getChangeTracker();
     * boolean[] dirty = {false};
     * Runnable invalidate = () -> dirty[0] = true;
     * changes.addListener(invalidate);
     * // 第二步：通过 setter 修改；下一次准备绘制时统一消费 dirty。
     * source.addWorldParam("ViewProjectionMatrix");
     * // 第三步：缓存销毁时解绑；重新创建缓存时重新订阅。
     * changes.removeListener(invalidate);
     * }</pre>
     * @return this source's mutation tracker
     */
    public com.jme3.util.ChangeTracker getChangeTracker() {
        if (changes == null) {
            changes = new com.jme3.util.ChangeTracker();
        }
        return changes;
    }

    private void publishChange() {
        contentRevision++;
        if (changes != null) {
            changes.invalidate();
        }
    }



    /**
     * Version #1: Separate shader language for each shader source.
     */
    public static final int SAVABLE_VERSION = 1;

    /**
     * The default technique name.
     *
     * The technique with this name is selected if no specific technique is
     * requested by the user. Currently set to "Default".
     */
    public static final String DEFAULT_TECHNIQUE_NAME = "Default";

    /** Material-owned depth technique. Its default name matches the scene depth resource. */
    public static final String SCENE_DEPTH = MaterialParams.SCENE_DEPTH;
    /** Material-owned deferred surface writer. */
    public static final String G_BUFFER = "GBuffer";
    /** Optional geometry pass for view-space normals. */
    public static final String PRE_NORMAL_PASS = "PreNormalPass";

    /**
     * Describes light rendering mode.
     */
    public enum LightMode {
        /**
         * Disable light-based rendering
         */
        Disable,

        /**
         * Enable light rendering by using a single pass.
         * <p>
         * An array of light positions and light colors is passed to the shader
         * containing the world light list for the geometry being rendered.
         */
        SinglePass,

        /**
         * Enable light rendering by using multi-pass rendering.
         * <p>
         * The geometry will be rendered once for each light. Each time the
         * light position and light color uniforms are updated to contain
         * the values for the current light. The ambient light color uniform
         * is only set to the ambient light color on the first pass, future
         * passes have it set to black.
         */
        MultiPass,

        /**
         * Enable light rendering by using a single pass, and also uses Image based lighting for global lighting
         * Usually used for PBR
         * <p>
         * An array of light positions and light colors is passed to the shader
         * containing the world light list for the geometry being rendered.
         * Light probes are also passed to the shader.
         */
        SinglePassAndImageBased,
        /** Ambient and probe evaluation for a deferred material surface pass. */
        DeferredSurface,

        /**
         * @deprecated OpenGL1 is not supported anymore
         */
        @Deprecated
        FixedPipeline,
        /**
         * Similar to {@link #SinglePass} except the type of each light is known
         * at shader compile time.
         * <p>
         * The advantage is that the shader can be much more efficient, i.e. not
         * do operations required for spot and point lights if it knows the
         * light is a directional light. The disadvantage is that the number of
         * shaders used balloons because of the variations in the number of
         * lights used by objects.
         */
        StaticPass
    }

    public enum ShadowMode {
        Disable,
        InPass,
        PostPass,
    }

    /**
     * Define in what space the light data should be sent to the shader.
     */
    public enum LightSpace {
        World,
        View,
        Legacy
    }

    private final EnumSet<Caps> requiredCaps = EnumSet.noneOf(Caps.class);
    private String name;
    private int sortId;

    private EnumMap<Shader.ShaderType,String> shaderLanguages;
    private EnumMap<Shader.ShaderType,String> shaderNames;

    private String shaderPrologue;
    private ArrayList<String> defineNames;
    private ArrayList<VarType> defineTypes;
    private HashMap<String, Integer> paramToDefineId;

    // Track the actual mapping here, including programmatic edits after registration.
    static final int FORWARD_SDF_GI = 1;
    static final int DEFERRED_SDF_GI = 2;
    static final int BAKED_DIRECT_LIGHTMAP = 4;
    private int giDefines;

    boolean mapsGiDefine(int flag) {
        return (giDefines & flag) != 0;
    }

    private final HashMap<DefineList, Shader> definesToShaderMap;
    private final IdentityHashMap<Shader, StaticGiShader> staticGiShaders;

    private boolean usesNodes = false;
    private List<ShaderNode> shaderNodes;
    private ShaderGenerationInfo shaderGenerationInfo;

    private boolean noRender = false;
    private RenderState renderState;
    private RenderState forcedRenderState;

    private LightMode lightMode = LightMode.Disable;
    private ShadowMode shadowMode = ShadowMode.Disable;
    private TechniqueDefLogic logic;
    private transient com.jme3.material.logic.TechniqueDrawCache drawCachePolicy;

    private ArrayList<UniformBinding> worldBinds;
    //The space in which the light should be transposed before sending to the shader.
    private LightSpace lightSpace;

    //used to find the best fit technique
    private float weight = 0;

    /**
     * Creates a new technique definition.
     * <p>
     * Used internally by the J3M/J3MD loader.
     *
     * @param name The name of the technique
     * @param sortId a unique ID for sorting
     */
    public TechniqueDef(String name, int sortId) {
        this();
        this.sortId = sortId;
        this.name = name;
    }

    /**
     * Serialization only. Do not use.
     */
    protected TechniqueDef() {
        shaderLanguages = new EnumMap<Shader.ShaderType, String>(Shader.ShaderType.class);
        shaderNames = new EnumMap<Shader.ShaderType, String>(Shader.ShaderType.class);
        defineNames = new ArrayList<String>();
        defineTypes = new ArrayList<VarType>();
        paramToDefineId = new HashMap<String, Integer>();
        definesToShaderMap = new HashMap<DefineList, Shader>();
        staticGiShaders = new IdentityHashMap<>();
        worldBinds = new ArrayList<>();
    }

    /**
     * @return A unique sort ID.
     * No other technique definition can have the same ID.
     */
    public int getSortId() {
        return sortId;
    }

    /**
     * Returns the name of this technique as specified in the J3MD file.
     * Default
     * techniques have the name {@link #DEFAULT_TECHNIQUE_NAME}.
     *
     * @return the name of this technique
     */
    public String getName() {
        return name;
    }

    /**
     * Returns the light mode.
     * @return the light mode.
     * @see LightMode
     */
    public LightMode getLightMode() {
        return lightMode;
    }

    /**
     * Set the light mode
     *
     * @param lightMode the light mode
     *
     * @see LightMode
     */
    public void setLightMode(LightMode lightMode) {
        publishChange();
        this.lightMode = lightMode;
        //if light space is not specified we set it to Legacy
        if (lightSpace == null) {
            if (lightMode== LightMode.MultiPass) {
                lightSpace = LightSpace.Legacy;
            } else {
                lightSpace = LightSpace.World;
            }
        }
    }

    public void setLogic(TechniqueDefLogic logic) {
        publishChange();
        this.logic = logic;
    }

    public TechniqueDefLogic getLogic() {
        return logic;
    }

    /**
     * Declares the extra dependencies of a custom Java rendering callback.
     * Null (the default) removes the declaration; built-in logic may still have
     * a backend-supplied policy. This runtime contract is not serialized and must
     * be registered again after loading. Set it on the rendering owner thread.
     * Backends without draw caching continue ordinary preparation. Registration
     * does not force caching of unsupported commands or resource-write hazards.
     * See {@link com.jme3.material.logic.TechniqueDrawCache} for a complete usage
     * example, callback restrictions, invalidation and snapshot lifetimes.
     * @param policy custom dependency declaration, or null to remove it
     */
    public void setDrawCachePolicy(com.jme3.material.logic.TechniqueDrawCache policy) {
        publishChange();
        drawCachePolicy = policy;
    }

    /** @return runtime custom-draw dependency declaration, or null for backend defaults */
    public com.jme3.material.logic.TechniqueDrawCache getDrawCachePolicy() {
        return drawCachePolicy;
    }

    /**
     * Returns the shadow mode.
     * @return the shadow mode.
     */
    public ShadowMode getShadowMode() {
        return shadowMode;
    }

    /**
     * Set the shadow mode.
     *
     * @param shadowMode the shadow mode.
     *
     * @see ShadowMode
     */
    public void setShadowMode(ShadowMode shadowMode) {
        publishChange();
        this.shadowMode = shadowMode;
    }

    /**
     * Returns the render state that this technique is using
     * @return the render state that this technique is using
     * @see #setRenderState(com.jme3.material.RenderState)
     */
    public RenderState getRenderState() {
        return renderState;
    }

    /**
     * Sets the render state that this technique is using.
     *
     * @param renderState the render state that this technique is using.
     *
     * @see RenderState
     */
    public void setRenderState(RenderState renderState) {
        publishChange();
        this.renderState = renderState;
    }

    /**
     * Sets if this technique should not be used to render.
     *
     * @param noRender not render or render ?
     *
     * @see #isNoRender()
     */
    public void setNoRender(boolean noRender) {
        publishChange();
        this.noRender = noRender;
    }

    /**
     * Returns true if this technique should not be used to render.
     * (e.g. to not render a material with default technique)
     *
     * @return true if this technique should not be rendered, false otherwise.
     *
     */
    public boolean isNoRender() {
        return noRender;
    }

    /**
     * Returns true if this technique uses Shader Nodes, false otherwise.
     *
     * @return true if this technique uses Shader Nodes, false otherwise.
     *
     */
    public boolean isUsingShaderNodes() {
        return usesNodes;
    }

    /**
     * Gets the {@link Caps renderer capabilities} that are required
     * by this technique.
     *
     * @return the required renderer capabilities
     */
    public EnumSet<Caps> getRequiredCaps() {
        return requiredCaps;
    }

    /**
     * Sets the shaders that this technique definition will use.
     *
     * @param vertexShader The name of the vertex shader
     * @param fragmentShader The name of the fragment shader
     * @param vertLanguage The vertex shader language
     * @param fragLanguage The fragment shader language
     */
    public void setShaderFile(String vertexShader, String fragmentShader, String vertLanguage, String fragLanguage) {
        publishChange();
        this.shaderLanguages.put(Shader.ShaderType.Vertex, vertLanguage);
        this.shaderNames.put(Shader.ShaderType.Vertex, vertexShader);
        this.shaderLanguages.put(Shader.ShaderType.Fragment, fragLanguage);
        this.shaderNames.put(Shader.ShaderType.Fragment, fragmentShader);

        requiredCaps.clear();
        Caps vertCap = Caps.valueOf(vertLanguage);
        requiredCaps.add(vertCap);
        Caps fragCap = Caps.valueOf(fragLanguage);
        requiredCaps.add(fragCap);

        weight = Math.max(vertCap.ordinal(), fragCap.ordinal());
    }

    /**
     * Set a string which is prepended to every shader used by this technique.
     *
     * Typically this is used for preset defines.
     *
     * @param shaderPrologue The prologue to append before the technique's shaders.
     */
    public void setShaderPrologue(String shaderPrologue) {
        publishChange();
        this.shaderPrologue = shaderPrologue;
    }

    /**
     * @return the shader prologue which is prepended to every shader.
     */
    public String getShaderPrologue() {
        return shaderPrologue;
    }

    /**
     * Returns the define name which the given material parameter influences.
     *
     * @param paramName The parameter name to look up
     * @return The define name
     *
     * @see #addShaderParamDefine(java.lang.String, com.jme3.shader.VarType, java.lang.String)
     */
    public String getShaderParamDefine(String paramName) {
        Integer defineId = paramToDefineId.get(paramName);
        if (defineId != null) {
            return defineNames.get(defineId);
        } else {
            return null;
        }
    }

    /**
     * Get the define ID for a given material parameter.
     *
     * @param paramName The parameter name to look up
     * @return The define ID, or null if not found.
     */
    public Integer getShaderParamDefineId(String paramName) {
        return paramToDefineId.get(paramName);
    }

    /**
     * Get the type of a particular define.
     *
     * @param defineId The define ID to lookup.
     * @return The type of the define, or null if not found.
     */
    public VarType getDefineIdType(int defineId) {
        return defineId < defineTypes.size() ? defineTypes.get(defineId) : null;
    }

    /**
     * Adds a define linked to a material parameter.
     * <p>
     * Any time the material parameter on the parent material is altered,
     * the appropriate define on the technique will be modified as well.
     * When set, the material parameter will be mapped to an integer define,
     * typically <code>1</code> if it is set, unless it is an integer or a float,
     * in which case it will be converted into an integer.
     *
     * @param paramName The name of the material parameter to link to.
     * @param paramType The type of the material parameter to link to.
     * @param defineName The name of the define parameter, e.g. USE_LIGHTING
     */
    public void addShaderParamDefine(String paramName, VarType paramType, String defineName) {
        publishChange();
        int defineId = defineNames.size();

        paramToDefineId.put(paramName, defineId);
        defineNames.add(defineName);
        defineTypes.add(paramType);
        if (MaterialParams.FORWARD_SDF_GI.equals(paramName)) {
            setGiDefine(FORWARD_SDF_GI, "FORWARD_SDF_GI".equals(defineName));
        } else if (MaterialParams.DEFERRED_SDF_GI.equals(paramName)) {
            setGiDefine(DEFERRED_SDF_GI, "DEFERRED_SDF_GI".equals(defineName));
        } else if ("GiBakedDirect".equals(paramName)) {
            setGiDefine(BAKED_DIRECT_LIGHTMAP, "BAKED_DIRECT_LIGHTMAP".equals(defineName));
        }
    }

    private void setGiDefine(int flag, boolean enabled) {
        if (enabled) {
            giDefines |= flag;
        } else {
            giDefines &= ~flag;
        }
    }

    /**
     * Add an unmapped define which can only be set by define ID.
     *
     * Unmapped defines are used by technique renderers to
     * configure the shader internally before rendering.
     *
     * @param defineName The define name to create
     * @param defineType the type for the new define
     * @return The define ID of the created define
     */
    public int addShaderUnmappedDefine(String defineName, VarType defineType) {
        publishChange();
        int defineId = defineNames.size();

        defineNames.add(defineName);
        defineTypes.add(defineType);
        return defineId;
    }

    /**
     * Get the names of all defines declared on this technique definition.
     *
     * The defines are returned in order of declaration.
     *
     * @return the names of all defines declared.
     */
    public String[] getDefineNames() {
        return defineNames.toArray(new String[0]);
    }

    /**
     * Get the types of all defines declared on this technique definition.
     *
     * The types are returned in order of declaration.
     *
     * @return the types of all defines declared.
     */
    public VarType[] getDefineTypes() {
        return defineTypes.toArray(new VarType[0]);
    }

    /**
     * Create a define list with the size matching the number
     * of defines on this technique.
     *
     * @return a define list with the size matching the number
     * of defines on this technique.
     */
    public DefineList createDefineList() {
        return new DefineList(defineNames.size());
    }

    private Shader loadShader(AssetManager assetManager, EnumSet<Caps> rendererCaps, DefineList defines) {
        StringBuilder sb = new StringBuilder();
        sb.append(shaderPrologue);
        defines.generateSource(sb, defineNames, defineTypes);
        String definesSourceCode = sb.toString();

        Shader shader;
        if (isUsingShaderNodes()) {
            ShaderGenerator shaderGenerator = assetManager.getShaderGenerator(rendererCaps);
            if (shaderGenerator == null) {
                throw new UnsupportedOperationException("ShaderGenerator was not initialized, "
                        + "make sure assetManager.getGenerator(caps) has been called");
            }
            shaderGenerator.initialize(this);
            shader = shaderGenerator.generateShader(definesSourceCode);
        } else {
            shader = new Shader();
            for (ShaderType type : ShaderType.values()) {
                String language = shaderLanguages.get(type);
                String shaderSourceAssetName = shaderNames.get(type);
                if (language == null || shaderSourceAssetName == null) {
                    continue;
                }
                String shaderSourceCode = (String) assetManager.loadAsset(shaderSourceAssetName);
                shader.addSource(type, shaderSourceAssetName, shaderSourceCode, definesSourceCode, language);
            }
        }

        for (final UniformBinding binding : worldBinds) {
            shader.addUniformBinding(binding);
        }

        return shader;
    }

    public Shader getShader(AssetManager assetManager, EnumSet<Caps> rendererCaps, DefineList defines) {
          Shader shader = definesToShaderMap.get(defines);
          if (shader == null) {
              shader = loadShader(assetManager, rendererCaps, defines);
              definesToShaderMap.put(defines.deepClone(), shader);
          }
          return shader;
     }

    // Keep geometry-only specialization outside mapped defines and material sort
    // keys. Shared materials can alternate static and dynamic draws without edits.
    Shader getStaticGiShader(Shader original) {
        StaticGiShader cached = staticGiShaders.get(original);
        if (cached != null && cached.matches(original)) {
            return cached.shader;
        }
        boolean supported = false;
        for (Shader.ShaderSource source : original.getSources()) {
            if (source.getType() == ShaderType.Fragment
                    && source.getSource().contains("#ifdef GI_STATIC_RECEIVER")) {
                supported = true;
                break;
            }
        }
        if (!supported) {
            // Old/custom shader sources retain their original transport policy.
            staticGiShaders.put(original, new StaticGiShader(original, original));
            return original;
        }
        Shader specialized = new Shader();
        for (Shader.ShaderSource source : original.getSources()) {
            String defines = source.getDefines();
            specialized.addSource(source.getType(), source.getName(), source.getSource(),
                    (defines == null ? "" : defines) + "\n#define GI_STATIC_RECEIVER 1\n", source.getLanguage());
        }
        for (Uniform uniform : original.getBoundUniformsView()) {
            specialized.addUniformBinding(uniform.getBinding());
        }
        staticGiShaders.put(original, new StaticGiShader(original, specialized));
        return specialized;
    }

    private static final class StaticGiShader {
        final Shader shader;
        final Shader.ShaderSource[] sources;
        final String[] sourceText;
        final String[] defines;
        final String[] languages;
        final String[] names;
        final Uniform[] boundUniforms;

        StaticGiShader(Shader original, Shader shader) {
            this.shader = shader;
            boundUniforms = original.getBoundUniformsView().toArray(new Uniform[0]);
            sources = original.getSources().toArray(new Shader.ShaderSource[0]);
            sourceText = new String[sources.length];
            defines = new String[sources.length];
            languages = new String[sources.length];
            names = new String[sources.length];
            for (int i = 0; i < sources.length; i++) {
                sourceText[i] = sources[i].getSource();
                defines[i] = sources[i].getDefines();
                languages[i] = sources[i].getLanguage();
                names[i] = sources[i].getName();
            }
        }

        boolean matches(Shader original) {
            if (sources.length != original.getSources().size()
                    || boundUniforms.length != original.getBoundUniformsView().size()) {
                return false;
            }
            for (int binding = 0; binding < boundUniforms.length; binding++) {
                if (boundUniforms[binding] != original.getBoundUniformsView().get(binding)) {
                    return false;
                }
            }
            int i = 0;
            // Strings are immutable; identity detects hot reload without hashing
            // the complete shader source for every geometry draw.
            for (Shader.ShaderSource source : original.getSources()) {
                if (source != sources[i] || source.getSource() != sourceText[i]
                        || source.getDefines() != defines[i] || source.getLanguage() != languages[i]
                        || source.getName() != names[i]) {
                    return false;
                }
                i++;
            }
            return true;
        }
    }

    /**
     * Sets the shaders that this technique definition will use.
     *
     * @param shaderNames EnumMap containing all shader names for this stage
     * @param shaderLanguages EnumMap containing all shader languages for this stage
     */
    public void setShaderFile(EnumMap<Shader.ShaderType, String> shaderNames,
            EnumMap<Shader.ShaderType, String> shaderLanguages) {
        publishChange();
        requiredCaps.clear();

        weight = 0;
        for (Shader.ShaderType shaderType : shaderNames.keySet()) {
            String language = shaderLanguages.get(shaderType);
            String shaderFile = shaderNames.get(shaderType);

            this.shaderLanguages.put(shaderType, language);
            this.shaderNames.put(shaderType, shaderFile);

            Caps cap = Caps.valueOf(language);
            requiredCaps.add(cap);
            weight = Math.max(weight, cap.ordinal());

            if (shaderType.equals(Shader.ShaderType.Geometry)) {
                requiredCaps.add(Caps.GeometryShader);
            } else if (shaderType.equals(Shader.ShaderType.TessellationControl)) {
                requiredCaps.add(Caps.TesselationShader);
            }
        }
    }

    /**
     * Returns the name of the fragment shader used by the technique, or null
     * if no fragment shader is specified.
     *
     * @return the name of the fragment shader to be used.
     */
    public String getFragmentShaderName() {
        return shaderNames.get(Shader.ShaderType.Fragment);
    }


    /**
     * Returns the name of the vertex shader used by the technique, or null
     * if no vertex shader is specified.
     *
     * @return the name of the vertex shader to be used.
     */
    public String getVertexShaderName() {
        return shaderNames.get(Shader.ShaderType.Vertex);
    }

    /**
     * Returns the language of the fragment shader used in this technique.
     *
     * @return the name of the language (such as "GLSL100")
     */
    public String getFragmentShaderLanguage() {
        return shaderLanguages.get(Shader.ShaderType.Fragment);
    }

    /**
     * Returns the language of the vertex shader used in this technique.
     *
     * @return the name of the language (such as "GLSL100")
     */
    public String getVertexShaderLanguage() {
        return shaderLanguages.get(Shader.ShaderType.Vertex);
    }

    /**Returns the language for each shader program
     * @param shaderType Fragment/Vertex/etcetera
     * @return the name of the language
     */
    public String getShaderProgramLanguage(Shader.ShaderType shaderType) {
        return shaderLanguages.get(shaderType);
    }
    /**Returns the name for each shader program
     * @param shaderType Fragment/Vertex/etcetera
     * @return the name of the program
     */
    public String getShaderProgramName(Shader.ShaderType shaderType) {
        return shaderNames.get(shaderType);
    }

    /**
     * returns the weight of the technique def
     *
     * @return the weight
     */
    public float getWeight() {
        return weight;
    }

    /**
     * Adds a new world parameter by the given name.
     *
     * @param name The world parameter to add.
     * @return True if the world parameter name was found and added
     * to the list of world parameters, false otherwise.
     */
    public boolean addWorldParam(String name) {
        publishChange();
        try {
            worldBinds.add(UniformBinding.valueOf(name));
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    public RenderState getForcedRenderState() {
        return forcedRenderState;
    }

    public void setForcedRenderState(RenderState forcedRenderState) {
        publishChange();
        this.forcedRenderState = forcedRenderState;
    }

    /**
     * Returns a list of world parameters that are used by this
     * technique definition.
     *
     * Prefer getWorldBindingsView() for inspection. This mutable getter disables
     * tracked-layout reuse for this definition; recreate it to restore tracking.
     * @return The list of world parameters
     */
    public List<UniformBinding> getWorldBindings() {
        drawLayoutExposed = true;
        return worldBinds;
    }

    @Override
    public void write(JmeExporter ex) throws IOException {
        OutputCapsule oc = ex.getCapsule(this);
        oc.write(name, "name", null);

        oc.write(shaderNames.get(Shader.ShaderType.Vertex), "vertName", null);
        oc.write(shaderNames.get(Shader.ShaderType.Fragment), "fragName", null);
        oc.write(shaderNames.get(Shader.ShaderType.Geometry), "geomName", null);
        oc.write(shaderNames.get(Shader.ShaderType.TessellationControl), "tsctrlName", null);
        oc.write(shaderNames.get(Shader.ShaderType.TessellationEvaluation), "tsevalName", null);
        oc.write(shaderLanguages.get(Shader.ShaderType.Vertex), "vertLanguage", null);
        oc.write(shaderLanguages.get(Shader.ShaderType.Fragment), "fragLanguage", null);
        oc.write(shaderLanguages.get(Shader.ShaderType.Geometry), "geomLanguage", null);
        oc.write(shaderLanguages.get(Shader.ShaderType.TessellationControl), "tsctrlLanguage", null);
        oc.write(shaderLanguages.get(Shader.ShaderType.TessellationEvaluation), "tsevalLanguage", null);

        oc.write(shaderPrologue, "shaderPrologue", null);
        oc.write(lightMode, "lightMode", LightMode.Disable);
        oc.write(shadowMode, "shadowMode", ShadowMode.Disable);
        oc.write(renderState, "renderState", null);
        oc.write(noRender, "noRender", false);
        oc.write(usesNodes, "usesNodes", false);
        oc.writeSavableArrayList((ArrayList)shaderNodes,"shaderNodes", null);
        oc.write(shaderGenerationInfo, "shaderGenerationInfo", null);

        // TODO: Finish this when Map<String, String> export is available
//        oc.write(defineParams, "defineParams", null);
        // TODO: Finish this when List<Enum> export is available
//        oc.write(worldBinds, "worldBinds", null);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void read(JmeImporter im) throws IOException {
        publishChange();
        InputCapsule ic = im.getCapsule(this);
        name = ic.readString("name", null);
        shaderNames.put(Shader.ShaderType.Vertex,ic.readString("vertName", null));
        shaderNames.put(Shader.ShaderType.Fragment,ic.readString("fragName", null));
        shaderNames.put(Shader.ShaderType.Geometry,ic.readString("geomName", null));
        shaderNames.put(Shader.ShaderType.TessellationControl,ic.readString("tsctrlName", null));
        shaderNames.put(Shader.ShaderType.TessellationEvaluation,ic.readString("tsevalName", null));
        shaderPrologue = ic.readString("shaderPrologue", null);
        lightMode = ic.readEnum("lightMode", LightMode.class, LightMode.Disable);
        shadowMode = ic.readEnum("shadowMode", ShadowMode.class, ShadowMode.Disable);
        renderState = (RenderState) ic.readSavable("renderState", null);
        noRender = ic.readBoolean("noRender", false);

        if (ic.getSavableVersion(TechniqueDef.class) == 0) {
            // Old version
            shaderLanguages.put(Shader.ShaderType.Vertex,ic.readString("shaderLang", null));
            shaderLanguages.put(Shader.ShaderType.Fragment,shaderLanguages.get(Shader.ShaderType.Vertex));
        } else {
            // New version
            shaderLanguages.put(Shader.ShaderType.Vertex,ic.readString("vertLanguage", null));
            shaderLanguages.put(Shader.ShaderType.Fragment,ic.readString("fragLanguage", null));
            shaderLanguages.put(Shader.ShaderType.Geometry,ic.readString("geomLanguage", null));
            shaderLanguages.put(Shader.ShaderType.TessellationControl,ic.readString("tsctrlLanguage", null));
            shaderLanguages.put(Shader.ShaderType.TessellationEvaluation,ic.readString("tsevalLanguage", null));
        }

        usesNodes = ic.readBoolean("usesNodes", false);
        shaderNodes = ic.readSavableArrayList("shaderNodes", null);
        shaderGenerationInfo = (ShaderGenerationInfo) ic.readSavable("shaderGenerationInfo", null);
    }

    public List<ShaderNode> getShaderNodes() {
        return shaderNodes;
    }

    public void setShaderNodes(List<ShaderNode> shaderNodes) {
        publishChange();
        this.shaderNodes = shaderNodes;
        usesNodes = true;
    }

    /**
     * Returns the Enum containing the ShaderProgramNames;
     * Prefer the corresponding read-only View accessor for inspection. Mutable
     * access disables tracked-layout reuse until the definition is recreated.
     * @return the pre-existing EnumMap
     */
    public EnumMap<Shader.ShaderType, String> getShaderProgramNames() {
        drawLayoutExposed = true;
        return shaderNames;
    }

    /**
     * Returns the Enum containing the ShaderProgramLanguages;
     * @return the pre-existing EnumMap
     */
    public EnumMap<Shader.ShaderType, String> getShaderProgramLanguages() {
        drawLayoutExposed = true;
        return shaderLanguages;
    }

    /**
     * Tracked declaration revision, or -1 after a mutable collection escapes.
     * Read-only views avoid per-Draw membership comparisons. Setters invalidate
     * the revision; legacy mutable getters retain their compatible validation.
     * Compare on the preparation thread, separately from GPU resource lifetime.
     * <pre>{@code
     * // 第一步：只读访问声明，不暴露可直接修改的集合。
     * var names = definition.getShaderProgramNamesView();
     * var languages = definition.getShaderProgramLanguagesView();
     * var bindings = definition.getWorldBindingsView();
     * long revision = definition.getDrawLayoutRevision();
     * // 第二步：版本非负且未变时，直接复用布局；通过 API 修改时使其失效。
     * boolean reusable = revision >= 0 && revision == definition.getDrawLayoutRevision();
     * definition.addWorldParam("ViewProjectionMatrix");
     * // 第三步：旧可变集合 API 仍可用，但缓存须恢复兼容校验。
     * }</pre>
     * @return tracked declaration revision or -1 for legacy mutable access
     */
    public long getDrawLayoutRevision() {
        return drawLayoutExposed ? -1 : contentRevision;
    }

    /** Read-only live view; usage and ownership are in getDrawLayoutRevision(). */
    public Map<Shader.ShaderType, String> getShaderProgramNamesView() {
        if (shaderNamesView == null) {
            shaderNamesView = java.util.Collections.unmodifiableMap(shaderNames);
        }
        return shaderNamesView;
    }

    /** Read-only live view; usage and ownership are in getDrawLayoutRevision(). */
    public Map<Shader.ShaderType, String> getShaderProgramLanguagesView() {
        if (shaderLanguagesView == null) {
            shaderLanguagesView = java.util.Collections.unmodifiableMap(shaderLanguages);
        }
        return shaderLanguagesView;
    }

    /** Read-only live view; usage and ownership are in getDrawLayoutRevision(). */
    public List<UniformBinding> getWorldBindingsView() {
        if (worldBindingsView == null) {
            worldBindingsView = java.util.Collections.unmodifiableList(worldBinds);
        }
        return worldBindingsView;
    }

    public ShaderGenerationInfo getShaderGenerationInfo() {
        return shaderGenerationInfo;
    }

    public void setShaderGenerationInfo(ShaderGenerationInfo shaderGenerationInfo) {
        publishChange();
        this.shaderGenerationInfo = shaderGenerationInfo;
    }

    @Override
    public String toString() {
        return "TechniqueDef[name=" + name
                + ", requiredCaps=" + requiredCaps
                + ", noRender=" + noRender
                + ", lightMode=" + lightMode
                + ", usesNodes=" + usesNodes
                + ", renderState=" + renderState
                + ", forcedRenderState=" + forcedRenderState + "]";
    }

    /**
     * Returns the space in which the light data should be passed to the shader.
     * @return the light space
     */
    public LightSpace getLightSpace() {
        return lightSpace;
    }

    /**
     * Sets the space in which the light data should be passed to the shader.
     * @param lightSpace the light space
     */
    public void setLightSpace(LightSpace lightSpace) {
        publishChange();
        this.lightSpace = lightSpace;
    }

    @Override
    public TechniqueDef clone() throws CloneNotSupportedException {
        //cannot use super.clone because of the final fields instance that would be shared by the clones.
        TechniqueDef clone = new TechniqueDef(name, sortId);

        clone.noRender = noRender;
        clone.lightMode = lightMode;
        clone.shadowMode = shadowMode;
        clone.lightSpace = lightSpace;
        clone.usesNodes = usesNodes;
        clone.shaderPrologue = shaderPrologue;

        clone.setShaderFile(shaderNames, shaderLanguages);

        clone.defineNames = new ArrayList<>(defineNames.size());
        clone.defineNames.addAll(defineNames);

        clone.defineTypes = new ArrayList<>(defineTypes.size());
        clone.defineTypes.addAll(defineTypes);

        clone.paramToDefineId = new HashMap<>(paramToDefineId.size());
        clone.paramToDefineId.putAll(paramToDefineId);
        clone.giDefines = giDefines;

        if (shaderNodes != null) {
            clone.shaderNodes = new ArrayList<>();
            for (ShaderNode shaderNode : shaderNodes) {
                clone.shaderNodes.add(shaderNode.clone());
            }
            clone.shaderGenerationInfo = shaderGenerationInfo.clone();
        }

        if (renderState != null) {
            clone.setRenderState(renderState.clone());
        }
        if (forcedRenderState != null) {
            clone.setForcedRenderState(forcedRenderState.clone());
        }

        try {
            clone.logic = logic.getClass().getConstructor(TechniqueDef.class).newInstance(clone);
        } catch (InstantiationException | IllegalAccessException
                | NoSuchMethodException | InvocationTargetException e) {
            e.printStackTrace();
        }

        clone.worldBinds = new ArrayList<>(worldBinds.size());
        clone.worldBindingsView = null;
        clone.worldBinds.addAll(worldBinds);

        return clone;
    }
}
