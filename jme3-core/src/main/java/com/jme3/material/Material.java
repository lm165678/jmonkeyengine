/*
 * Copyright (c) 2009-2025 jMonkeyEngine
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

import com.jme3.asset.AssetKey;
import com.jme3.asset.AssetManager;
import com.jme3.asset.CloneableSmartAsset;
import com.jme3.export.InputCapsule;
import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.export.OutputCapsule;
import com.jme3.export.Savable;
import com.jme3.light.Light;
import com.jme3.light.LightList;
import com.jme3.material.RenderState.BlendMode;
import com.jme3.material.RenderState.FaceCullMode;
import com.jme3.material.TechniqueDef.LightMode;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.TextureUnitException;
import com.jme3.renderer.queue.RenderQueue.Bucket;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mobility;
import com.jme3.shader.*;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.TextureImage;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.ListMap;
import com.jme3.util.SafeArrayList;

import java.io.IOException;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * <code>Material</code> describes the rendering style for a given
 * {@link Geometry}.
 * <p>A material is essentially a list of {@link MatParam parameters},
 * those parameters map to uniforms which are defined in a shader.
 * Setting the parameters can modify the behavior of a
 * shader.
 * </p>
 *
 * @author Kirill Vainer
 */
public class Material implements CloneableSmartAsset, Cloneable, Savable {

    // Version #2: Fixed issue with RenderState.apply*** flags not getting exported
    public static final int SAVABLE_VERSION = 2;
    private static final Logger logger = Logger.getLogger(Material.class.getName());

    private AssetKey<?> key;
    private String name;
    private MaterialDef def;
    private ListMap<String, MatParam> paramValues = new ListMap<>();
    private Technique technique;
    private HashMap<String, Technique> techniques = new HashMap<>();
    private RenderState additionalState = null;
    private long contentRevision;
    private transient boolean trackedParameterValues;
    private transient long giBindingsRevision = -1;
    private transient GiReceiverState giReceiverState;
    private transient int giBindingCount;
    private transient com.jme3.util.ChangeTracker inputChanges;

    /**
     * Runtime mutation counter for scene-resource caches; not serialized. Parameter,
     * texture and transparency setters increment it. Direct mutation of a returned
     * parameter value requires reassigning it with setParam (or refreshing the
     * dependent subtree). Render-state changes are tracked separately by consumers.
     * <pre>{@code
     * // 第一步：读取版本建立缓存；不要计算整张纹理像素的 hash。
     * long revision = material.getContentRevision();
     * // 第二步：通过 setter 更新参数，使 GPU Scene 自动重新分组。
     * material.setColor("Color", ColorRGBA.Red);
     * // 第三步：版本变化时更新依赖资源；版本只在当前运行期有效。
     * boolean changed = revision != material.getContentRevision();
     * }</pre>
     * @return monotonically increasing runtime parameter revision
     */
    public long getContentRevision() {
        return contentRevision;
    }

    private final RenderState mergedRenderState = new RenderState();
    private boolean transparent = false;
    private Boolean isOpaqueMasked;
    private boolean receivesShadows = false;
    private int sortingId = -1;
    // Rebuilt only when texture parameters are added/removed. Values and native
    // image IDs are still read on each sort-ID invalidation (including technique
    // switches). Non-texture GI/uniform parameters cannot affect this key.
    private transient MatParam[] sortingTextures;

    /**
     * Manages and tracks texture and buffer binding units for rendering.
     * Used internally by the Material class.
     */
    public static class BindUnits {
        /** The current texture unit counter. */
        public int textureUnit = 0;
        /** The current buffer unit counter. */
        public int bufferUnit = 0;
    }
    private BindUnits bindUnits = new BindUnits();

    /**
     * Constructs a new Material instance based on a provided MaterialDef.
     * The material's parameters will be initialized with default values from the definition.
     *
     * @param def The material definition to use (cannot be null).
     * @throws IllegalArgumentException if def is null.
     */
    public Material(MaterialDef def) {
        if (def == null) {
            throw new IllegalArgumentException("Material definition cannot be null");
        }
        this.def = def;

        // Load default values from definition (if any)
        for (MatParam param : def.getMaterialParams()) {
            if (param.getValue() != null) {
                setParam(param.getName(), param.getVarType(), param.getValue());
            }
        }
    }

    /**
     * Constructs a new Material by loading its MaterialDef from the asset manager.
     *
     * @param assetManager The asset manager to load the MaterialDef from.
     * @param defName      The asset path of the .j3md file.
     */
    public Material(AssetManager assetManager, String defName) {
        this(assetManager.loadAsset(new AssetKey<MaterialDef>(defName)));
    }

    /**
     * For serialization only. Do not use.
     */
    public Material() {
    }

    /**
     * Returns the asset key name of the asset from which this material was loaded.
     * <p>This value will be null unless this material was loaded from a .j3m file.</p>
     *
     * @return Asset key name of the .j3m file, or null if not loaded from a file.
     */
    public String getAssetName() {
        return key != null ? key.getName() : null;
    }

    /**
     * Returns the user-defined name of the material.
     * This name is distinct from the asset name and may be null or not unique.
     *
     * @return The name of the material, or null.
     */
    public String getName() {
        return name;
    }

    /**
     * Sets the user-defined name of the material.
     * The name is not the same as the asset name.
     * It can be null, and there is no guarantee of its uniqueness.
     *
     * @param name The name of the material.
     */
    public void setName(String name) {
        this.name = name;
    }

    @Override
    public void setKey(AssetKey key) {
        this.key = key;
    }

    @Override
    public AssetKey getKey() {
        return key;
    }

    /**
     * Returns the sorting ID or sorting index for this material.
     *
     * <p>The sorting ID is used internally by the system to sort rendering
     * of geometries. It sorted to reduce shader switches, if the shaders
     * are equal, then it is sorted by textures.
     * Texture-parameter membership is cached internally; current texture values
     * and native image IDs still participate whenever the sort ID is invalidated.
     * Parameter setters, cloning and loading maintain this cache automatically.
     *
     * @return The sorting ID used for sorting geometries for rendering.
     */
    public int getSortId() {
        if (sortingId == -1 && technique != null) {
            sortingId = technique.getSortId() << 16;
            int texturesSortId = 17;
            if (sortingTextures == null) {
                java.util.ArrayList<MatParam> textures = new java.util.ArrayList<>();
                for (int i = 0; i < paramValues.size(); i++) {
                    MatParam parameter = paramValues.getValue(i);
                    if (parameter.getVarType().isTextureType()) {
                        textures.add(parameter);
                    }
                }
                sortingTextures = textures.toArray(new MatParam[0]);
            }
            for (MatParam param : sortingTextures) {
                Texture texture = (Texture) param.getValue();
                if (texture == null) {
                    continue;
                }
                Image image = texture.getImage();
                if (image == null) {
                    continue;
                }
                int textureId = image.getId();
                if (textureId == -1) {
                    textureId = 0;
                }
                texturesSortId = texturesSortId * 23 + textureId;
            }
            sortingId |= texturesSortId & 0xFFFF;
        }
        return sortingId;
    }

    /**
     * Clones this material. The result is returned.
     */
    @Override
    public Material clone() {
        try {
            Material mat = (Material) super.clone();
            mat.trackedParameterValues = false;
            mat.giBindingsRevision = -1;
            mat.giReceiverState = null;
            mat.inputChanges = null;

            if (additionalState != null) {
                mat.additionalState = additionalState.clone();
            }
            mat.technique = null;
            mat.techniques = new HashMap<String, Technique>();

            mat.paramValues = new ListMap<String, MatParam>();
            for (int i = 0; i < paramValues.size(); i++) {
                Map.Entry<String, MatParam> entry = paramValues.getEntry(i);
                MatParam parameter = entry.getValue().clone();
                parameter.owner = mat;
                mat.paramValues.put(entry.getKey(), parameter);
            }

            mat.sortingId = -1;
            mat.sortingTextures = null;

            return mat;
        } catch (CloneNotSupportedException ex) {
            throw new AssertionError(ex);
        }
    }

    /**
     * Compares two materials for content equality.
     * This methods compare definition, parameters, additional render states.
     * Since materials are mutable objects, implementing equals() properly is not possible,
     * hence the name contentEquals().
     *
     * @param otherObj the material to compare to this material
     * @return true if the materials are equal.
     */
    public boolean contentEquals(Object otherObj) {
        if (!(otherObj instanceof Material)) {
            return false;
        }

        Material other = (Material) otherObj;

        // Early exit if the material are the same object
        if (this == other) {
            return true;
        }

        // Check material definition
        if (this.getMaterialDef() != other.getMaterialDef()
                || !java.util.Objects.equals(isOpaqueMasked, other.isOpaqueMasked)) {
            return false;
        }

        // Early exit if the size of the params is different
        if (this.paramValues.size() != other.paramValues.size()) {
            return false;
        }

        // Checking technique
        if (this.technique != null || other.technique != null) {
            // Techniques are considered equal if their names are the same
            // E.g. if user chose custom technique for one material but
            // uses default technique for other material, the materials
            // are not equal.
            String thisDefName = this.technique != null
                    ? this.technique.getDef().getName()
                    : TechniqueDef.DEFAULT_TECHNIQUE_NAME;

            String otherDefName = other.technique != null
                    ? other.technique.getDef().getName()
                    : TechniqueDef.DEFAULT_TECHNIQUE_NAME;

            if (!thisDefName.equals(otherDefName)) {
                return false;
            }
        }

        // Read-only comparison must not expose a mutable map view to caches.
        for (int i = 0; i < paramValues.size(); i++) {
            String paramKey = paramValues.getKey(i);
            MatParam thisParam = this.getParam(paramKey);
            MatParam otherParam = other.getParam(paramKey);

            // This param does not exist in compared mat
            if (otherParam == null) {
                return false;
            }

            if (!otherParam.equals(thisParam)) {
                return false;
            }
        }

        // Comparing additional render states
        if (additionalState == null) {
            if (other.additionalState != null) {
                return false;
            }
        } else {
            if (!additionalState.equals(other.additionalState)) {
                return false;
            }
        }

        return true;
    }

    /**
     * Works like {@link Object#hashCode() } except it may change together with the material as the material is mutable by definition.
     *
     * @return value for use in hashing
     */
    public int contentHashCode() {
        int hash = 7;
        hash = 29 * hash + (this.def != null ? this.def.hashCode() : 0);
        hash = 29 * hash + (this.paramValues != null ? this.paramValues.hashCode() : 0);
        hash = 29 * hash + (this.technique != null ? this.technique.getDef().getName().hashCode() : 0);
        hash = 29 * hash + (this.additionalState != null ? this.additionalState.contentHashCode() : 0);
        if (isOpaqueMasked != null) {
            hash = 29 * hash + isOpaqueMasked.hashCode();
        }
        return hash;
    }

    /**
     * Returns the currently active technique.
     * <p>
     * The technique is selected automatically by the {@link RenderManager}
     * based on system capabilities. Users may select their own
     * technique by using
     * {@link #selectTechnique(java.lang.String, com.jme3.renderer.RenderManager) }.
     *
     * @return the currently active technique.
     *
     * @see #selectTechnique(java.lang.String, com.jme3.renderer.RenderManager)
     */
    public Technique getActiveTechnique() {
        return technique;
    }

    /**
     * Check if the transparent value marker is set on this material.
     * @return True if the transparent value marker is set on this material.
     * @see #setTransparent(boolean)
     */
    public boolean isTransparent() {
        return transparent;
    }

    /**
     * Set the transparent value marker.
     *
     * <p>This value is merely a marker, by itself it does nothing.
     * Generally model loaders will use this marker to indicate further
     * up that the material is transparent and therefore any geometries
     * using it should be put into the {@link Bucket#Transparent transparent
     * bucket}.
     *
     * @param transparent the transparent value marker.
     */
    public void setTransparent(boolean transparent) {
        contentRevision++;
        this.transparent = transparent;
    }

    /**
     * Marks a material's coverage contract for the depth prepass. This is a
     * classification hint, independent of blending and the shader threshold.
     * Custom cutouts must provide a matching SceneDepth technique. Serialized
     * as IsOpaqueMasked On/Off in a j3m, omitted for automatic detection.
     * <pre>{@code
     * // 第一步：在渲染线程上配置材质的实际裁剪行为。
     * material.setFloat("AlphaDiscardThreshold", 0.5f);
     * material.getAdditionalRenderState().setBlendMode(RenderState.BlendMode.Off);
     * // 第二步：手动标记裁剪，或传入 null 恢复自动识别。
     * material.setOpaqueMasked(true);
     * material.setOpaqueMasked(null);
     * }</pre>
     * @param enabled true for cutouts, false for solid, null for automatic
     */
    public void setOpaqueMasked(Boolean enabled) {
        if (!java.util.Objects.equals(isOpaqueMasked, enabled)) {
            isOpaqueMasked = enabled;
            contentRevision++;
        }
    }

    /** @return explicit coverage hint, or null for automatic detection */
    public Boolean getOpaqueMaskedOverride() {
        return isOpaqueMasked;
    }

    /** @return whether the shader is marked for discard, before blend classification */
    public boolean isAlphaDiscard() {
        return isOpaqueMasked != null ? isOpaqueMasked : getParam("AlphaDiscardThreshold") != null;
    }

    /** @return true only for unblended alpha-discard material instances */
    public boolean isOpaqueMasked() {
        return (additionalState == null || additionalState.getBlendMode() == RenderState.BlendMode.Off)
                && isAlphaDiscard();
    }

    /**
     * Check if the material should receive shadows or not.
     *
     * @return True if the material should receive shadows.
     *
     * @see Material#setReceivesShadows(boolean)
     */
    public boolean isReceivesShadows() {
        return receivesShadows;
    }

    /**
     * Set if the material should receive shadows or not.
     *
     * <p>This value is merely a marker, by itself it does nothing.
     * Generally model loaders will use this marker to indicate
     * the material should receive shadows and therefore any
     * geometries using it should have {@link com.jme3.renderer.queue.RenderQueue.ShadowMode#Receive} set
     * on them.
     *
     * @param receivesShadows if the material should receive shadows or not.
     */
    public void setReceivesShadows(boolean receivesShadows) {
        contentRevision++;
        this.receivesShadows = receivesShadows;
    }

    /**
     * Acquire the additional {@link RenderState render state} to apply
     * for this material.
     *
     * <p>The first call to this method will create an additional render
     * state which can be modified by the user to apply any render
     * states in addition to the ones used by the renderer. Only render
     * states which are modified in the additional render state will be applied.
     *
     * @return The additional render state.
     */
    public RenderState getAdditionalRenderState() {
        if (additionalState == null) {
            additionalState = RenderState.ADDITIONAL.clone();
        }
        return additionalState;
    }

    /**
     * Get the material definition (.j3md file info) that <code>this</code>
     * material is implementing.
     *
     * @return the material definition this material implements.
     */
    public MaterialDef getMaterialDef() {
        return def;
    }

    /**
     * Returns the parameter set on this material with the given name,
     * returns <code>null</code> if the parameter is not set.
     *
     * @param name The parameter name to look up.
     * @return The MatParam if set, or null if not set.
     */
    public MatParam getParam(String name) {
        return paramValues.get(name);
    }

    /**
     * Returns the current parameter's value.
     * The value is an alias. Silent edits of its fields or array elements are
     * unsupported; publish changes through setParam/setColor or the parameter's
     * markValueUpdated(). Reading and modifying a clone remain valid.
     *
     * @param <T> the expected type of the parameter value
     * @param name the parameter name to look up.
     * @return current value or null if the parameter wasn't set.
     */
    @SuppressWarnings("unchecked")
    public <T> T getParamValue(final String name) {
        final MatParam param = paramValues.get(name);
        return param == null ? null : (T) param.getValue();
    }

    /**
     * Returns the texture parameter set on this material with the given name,
     * returns <code>null</code> if the parameter is not set.
     *
     * @param name The parameter name to look up.
     * @return The MatParamTexture if set, or null if not set.
     */
    public MatParamTexture getTextureParam(String name) {
        MatParam param = paramValues.get(name);
        if (param instanceof MatParamTexture) {
            return (MatParamTexture) param;
        }
        return null;
    }

    /**
     * Returns a collection of all parameters set on this material.
     *
     * @return a collection of all parameters set on this material.
     *
     * @see #setParam(java.lang.String, com.jme3.shader.VarType, java.lang.Object)
     */
    public Collection<MatParam> getParams() {
        return paramValues.values();
    }

    /**
     * Returns the ListMap of all parameters set on this material.
     *
     * @return a ListMap of all parameters set on this material.
     *
     * @see #setParam(java.lang.String, com.jme3.shader.VarType, java.lang.Object)
     */
    public ListMap<String, MatParam> getParamsMap() {
        return paramValues;
    }

    /**
     * Check if setting the parameter given the type and name is allowed.
     * @param type The type that the "set" function is designed to set
     * @param name The name of the parameter
     */
    private void checkSetParam(VarType type, String name) {
        MatParam paramDef = def.getMaterialParam(name);
        if (paramDef == null) {
            throw new IllegalArgumentException("Material parameter is not defined: " + name);
        }
        if (type != null && paramDef.getVarType() != type) {
            logger.log(Level.WARNING, "Material parameter being set: {0} with "
                    + "type {1} doesn''t match definition types {2}", new Object[]{name, type.name(), paramDef.getVarType()});
        }
    }

    /**
     * Returns a notification source for prepared material inputs on the owning
     * thread. Parameters created by this material publish through their stable
     * named binding, which survives temporary removal and equivalent replacement.
     * Foreign parameters inserted through getParamsMap() use their own tracker;
     * such consumers must additionally observe the map's binding notification.
     * This does not update shader defines; use setParam() for define changes.
     * No subscriptions are installed until this method is called. Clones start
     * with independent tracking. Remove cache listeners when retiring a record.
     * <pre>{@code
     * // 第一步：准备缓存时订阅参数的稳定通知源，不在每次绘制时创建订阅。
     * MatParam parameter = material.getParam("Color");
     * var changes = material.getParamValueChangeTracker(parameter);
     * java.util.concurrent.atomic.AtomicBoolean dirty = new java.util.concurrent.atomic.AtomicBoolean();
     * Runnable invalidate = () -> dirty.set(true);
     * changes.addListener(invalidate);
     * // 第二步：setter 或显式发布会通知；只改颜色字段而不发布不受支持。
     * parameter.setValue(ColorRGBA.Red);
     * // 第三步：绑定替换后重新取得通知源；销毁缓存时解除订阅。
     * changes.removeListener(invalidate);
     * }</pre>
     * @param parameter parameter currently being captured
     * @return owner-thread value notification source
     */
    public com.jme3.util.ChangeTracker getParamValueChangeTracker(MatParam parameter) {
        if (parameter.owner != this) {
            return parameter.getChangeTracker();
        }
        trackedParameterValues = true;
        return paramValues.getMappingChangeTracker(parameter.getName());
    }

    /**
     * Returns coalesced owner-thread notifications for material-owned parameters.
     * Each edit advances the revision; callbacks coalesce until consumption.
     * Mutable map views/foreign parameters need their own mapping/value checks.
     * This is a CPU preparation signal, not a GPU fence or a shader-define update.
     * Clones start with an independent tracker. Ordinary rendering does not
     * allocate a tracker unless a prepared-input consumer requests one.
     * <pre>{@code
     * // 第一步：缓存准备时订阅材质；参数 setter 主动通知，不轮询可变值。
     * var changes = material.getInputChangeTracker();
     * java.util.concurrent.atomic.AtomicBoolean dirty = new java.util.concurrent.atomic.AtomicBoolean();
     * Runnable invalidate = () -> dirty.set(true);
     * changes.addListener(invalidate);
     * material.setColor("Color", ColorRGBA.Red);
     * // 第二步：完成本轮消费后记录版本；后续仍须比较版本以处理多个消费者。
     * long consumed = changes.getRevision();
     * changes.acknowledge();
     * // 第三步：销毁缓存时解除订阅；同帧后续 setter 会再次通知。
     * changes.removeListener(invalidate);
     * }</pre>
     * @return material-owned parameter publication source
     */
    public com.jme3.util.ChangeTracker getInputChangeTracker() {
        trackedParameterValues = true;
        if (inputChanges == null) {
            inputChanges = new com.jme3.util.ChangeTracker();
        }
        return inputChanges;
    }

    private void inputsChanged() {
        if (inputChanges != null) {
            inputChanges.invalidateCoalesced();
        }
    }

    /**
     * Returns shared material switches before scene overrides. See
     * {@link Geometry#getGiReceiverState()} for draw usage. Structural edits
     * advance the map revision. An escaped entry set or a foreign binding
     * can bypass setters, so it must use the conservative read path.
     * @return the current material-only receiver switches
     */
    public GiReceiverState getGiReceiverState() {
        long revision = paramValues.getBindingRevision();
        if (revision < 0 || revision != giBindingsRevision || giBindingCount != paramValues.size()) {
            giBindingsRevision = revision;
            giBindingCount = paramValues.size();
            giReceiverState = GiReceiverState.read(this, giReceiverState);
        }
        return giReceiverState;
    }

    void invalidateGiReceiverState() {
        giBindingsRevision = -1;
    }

    void giParameterChanged(String name) {
        if (giBindingsRevision >= 0 && GiReceiverState.flag(name) != 0) {
            invalidateGiReceiverState();
        }
    }

    boolean hasTrackedParameterValues() {
        return trackedParameterValues;
    }

    void parameterValueChanged(MatParam parameter) {
        // A retained reference to a detached parameter must not affect its replacement.
        if (paramValues.get(parameter.getName()) == parameter) {
            inputsChanged();
            paramValues.notifyValueChanged(parameter.getName());
        }
    }

    /**
     * Pass a parameter to the material shader.
     *
     * @param name the name of the parameter defined in the material definition (.j3md)
     * @param type the type of the parameter {@link VarType}
     * @param value the value of the parameter
     */
    public void setParam(String name, VarType type, Object value) {
        contentRevision++;
        checkSetParam(type, name);

        if (type.isTextureType()) {
            setTextureParam(name, type, (Texture)value);
        } else {
            MatParam val = getParam(name);
            if (val == null) {
                val = new MatParam(type, name, value);
                val.owner = this;
                paramValues.put(name, val);
                inputsChanged();
            } else {
                val.setValue(value);
            }

            if (technique != null) {
                technique.notifyParamChanged(name, type, value);
            }
            if (type.isImageType()) {
                // recompute sort id
                sortingId = -1;
            }
        }
    }

    /**
     * Pass a parameter to the material shader.
     *
     * @param name the name of the parameter defined in the material definition (j3md)
     * @param value the value of the parameter
     */
    public void setParam(String name, Object value) {
        MatParam p = getMaterialDef().getMaterialParam(name);
        setParam(name, p.getVarType(), value);
    }

    /**
     * Clear a parameter from this material. The parameter must exist
     * @param name the name of the parameter to clear
     */
    public void clearParam(String name) {
        contentRevision++;
        checkSetParam(null, name);
        MatParam matParam = getParam(name);
        if (matParam == null) {
            return;
        }

        paramValues.remove(name);
        inputsChanged();
        if (matParam.owner == this) {
            matParam.owner = null;
        }
        if (matParam instanceof MatParamTexture) {
            sortingTextures = null;
            sortingId = -1;
        }
        if (technique != null) {
            technique.notifyParamChanged(name, null, null);
        }
    }

    /**
     * Set a texture parameter.
     *
     * @param name The name of the parameter
     * @param type The variable type {@link VarType}
     * @param value The texture value of the parameter.
     *
     * @throws IllegalArgumentException is value is null
     */
    public void setTextureParam(String name, VarType type, Texture value) {
        contentRevision++;
        if (value == null) {
            throw new IllegalArgumentException();
        }

        checkSetParam(type, name);
        MatParamTexture param = getTextureParam(name);

        checkTextureParamColorSpace(name, value);
        ColorSpace colorSpace = value.getImage() != null ? value.getImage().getColorSpace() : null;

        if (param == null) {
            param = new MatParamTexture(type, name, value, colorSpace);
            param.owner = this;
            paramValues.put(name, param);
            inputsChanged();
            sortingTextures = null;
        } else {
            param.setTextureValue(value);
            param.setColorSpace(colorSpace);
        }

        if (technique != null) {
            technique.notifyParamChanged(name, type, value);
        }

        // need to recompute sort ID
        sortingId = -1;
    }

    private void checkTextureParamColorSpace(String name, Texture value) {
        MatParamTexture paramDef = (MatParamTexture) def.getMaterialParam(name);
        if (paramDef.getColorSpace() != null && paramDef.getColorSpace() != value.getImage().getColorSpace()) {
            value.getImage().setColorSpace(paramDef.getColorSpace());
            if (logger.isLoggable(Level.FINE)) {
                logger.log(Level.FINE, "Material parameter {0} needs a {1} texture, "
                                + "texture {2} was switched to {3} color space.",
                        new Object[]{name, paramDef.getColorSpace().toString(),
                                value.getName(),
                                value.getImage().getColorSpace().name()});
            }
        } else if (paramDef.getColorSpace() == null && value.getName() != null && value.getImage().getColorSpace() == ColorSpace.Linear) {
            logger.log(Level.WARNING,
                    "The texture {0} has linear color space, but the material "
                            + "parameter {2} specifies no color space requirement, this may "
                            + "lead to unexpected behavior.\nCheck if the image "
                            + "was not set to another material parameter with a linear "
                            + "color space, or that you did not set the ColorSpace to "
                            + "Linear using texture.getImage.setColorSpace().",
                    new Object[]{value.getName(), value.getImage().getColorSpace().name(), name});
        }
    }

    /**
     * Pass a texture to the material shader.
     *
     * @param name  the name of the texture defined in the material definition
     *              (.j3md) (e.g. Texture for Lighting.j3md)
     * @param value the Texture object previously loaded by the asset manager
     */
    public void setTexture(String name, Texture value) {
        if (value == null) {
            // clear it
            clearParam(name);
            return;
        }

        VarType paramType = null;
        switch (value.getType()) {
            case TwoDimensional:
                paramType = VarType.Texture2D;
                break;
            case TwoDimensionalArray:
                paramType = VarType.TextureArray;
                break;
            case ThreeDimensional:
                paramType = VarType.Texture3D;
                break;
            case CubeMap:
                paramType = VarType.TextureCubeMap;
                break;
            default:
                throw new UnsupportedOperationException("Unknown texture type: " + value.getType());
        }

        setTextureParam(name, paramType, value);
    }

    /**
     * Pass a Matrix4f to the material shader.
     *
     * @param name the name of the matrix defined in the material definition (j3md)
     * @param value the Matrix4f object
     */
    public void setMatrix4(String name, Matrix4f value) {
        setParam(name, VarType.Matrix4, value);
    }

    /**
     * Pass a boolean to the material shader.
     *
     * @param name the name of the boolean defined in the material definition (j3md)
     * @param value the boolean value
     */
    public void setBoolean(String name, boolean value) {
        setParam(name, VarType.Boolean, value);
    }

    /**
     * Pass a float to the material shader.
     *
     * @param name the name of the float defined in the material definition (j3md)
     * @param value the float value
     */
    public void setFloat(String name, float value) {
        setParam(name, VarType.Float, value);
    }

    /**
     * Pass a float to the material shader.  This version avoids auto-boxing
     * if the value is already a Float.
     *
     * @param name the name of the float defined in the material definition (j3md)
     * @param value the float value
     */
    public void setFloat(String name, Float value) {
        setParam(name, VarType.Float, value);
    }

    /**
     * Pass an int to the material shader.
     *
     * @param name the name of the int defined in the material definition (j3md)
     * @param value the int value
     */
    public void setInt(String name, int value) {
        setParam(name, VarType.Int, value);
    }

    /**
     * Pass a Color to the material shader.
     *
     * @param name the name of the color defined in the material definition (j3md)
     * @param value the ColorRGBA value
     */
    public void setColor(String name, ColorRGBA value) {
        setParam(name, VarType.Vector4, value);
    }

    /**
     * Pass a uniform buffer object to the material shader.
     *
     * @param name  the name of the buffer object defined in the material definition (j3md).
     * @param value the buffer object.
     */
    public void setUniformBufferObject(final String name, final BufferObject value) {
        setParam(name, VarType.UniformBufferObject, value);
    }

    /**
     * Pass a shader storage buffer object to the material shader.
     *
     * @param name  the name of the buffer object defined in the material definition (j3md).
     * @param value the buffer object.
     */
    public void setShaderStorageBufferObject(final String name, final BufferObject value) {
        setParam(name, VarType.ShaderStorageBufferObject, value);
    }

    /**
     * Pass a Vector2f to the material shader.
     *
     * @param name the name of the Vector2f defined in the material definition (j3md)
     * @param value the Vector2f value
     */
    public void setVector2(String name, Vector2f value) {
        setParam(name, VarType.Vector2, value);
    }

    /**
     * Pass a Vector3f to the material shader.
     *
     * @param name the name of the Vector3f defined in the material definition (j3md)
     * @param value the Vector3f value
     */
    public void setVector3(String name, Vector3f value) {
        setParam(name, VarType.Vector3, value);
    }

    /**
     * Pass a Vector4f to the material shader.
     *
     * @param name the name of the Vector4f defined in the material definition (j3md)
     * @param value the Vector4f value
     */
    public void setVector4(String name, Vector4f value) {
        setParam(name, VarType.Vector4, value);
    }

    /**
     * Select the technique to use for rendering this material.
     * <p>
     * Any candidate technique for selection (either default or named)
     * must be verified to be compatible with the system, for that, the
     * <code>renderManager</code> is queried for capabilities.
     * <p>
     * Switching to and from PreShadow can reuse unchanged defines. Standard
     * shadow draws retain the order of resource bindings and read live values
     * for the uniforms referenced by the shader. Continue to edit parameters
     * on the render thread through the material setters. Custom technique
     * logic retains the complete parameter list.
     *
     * @param name The name of the technique to select, pass
     * {@link TechniqueDef#DEFAULT_TECHNIQUE_NAME} to select one of the default
     * techniques.
     * @param renderManager The {@link RenderManager render manager}
     * to query for capabilities.
     *
     * @throws IllegalArgumentException If no technique exists with the given
     * name.
     * @throws UnsupportedOperationException If no candidate technique supports
     * the system capabilities.
     */
    public void selectTechnique(String name, final RenderManager renderManager) {
        // check if already created
        Technique tech = techniques.get(name);
        // When choosing technique, we choose one that
        // supports all the caps.
        if (tech == null) {
            EnumSet<Caps> rendererCaps = renderManager.getRenderer().getCaps();
            List<TechniqueDef> techDefs = def.getTechniqueDefs(name);
            if (techDefs == null || techDefs.isEmpty()) {
                throw new IllegalArgumentException(
                        String.format("The requested technique %s is not available on material %s", name, def.getName()));
            }

            TechniqueDef lastTech = null;
            float weight = 0;
            for (TechniqueDef techDef : techDefs) {
                if (rendererCaps.containsAll(techDef.getRequiredCaps())) {
                    float techWeight = techDef.getWeight() + (techDef.getLightMode() == renderManager.getPreferredLightMode() ? 10f : 0);
                    if (techWeight > weight) {
                        tech = new Technique(this, techDef);
                        techniques.put(name, tech);
                        weight = techWeight;
                    }
                }
                lastTech = techDef;
            }
            if (tech == null) {
                throw new UnsupportedOperationException(
                        String.format("No technique '%s' on material "
                                + "'%s' is supported by the video hardware. "
                                + "The capabilities %s are required.",
                                name, def.getName(), lastTech.getRequiredCaps()));
            }
            if (logger.isLoggable(Level.FINE)) {
                logger.log(Level.FINE, this.getMaterialDef().getName() + " selected technique def " + tech.getDef());
            }
        } else if (technique == tech) {
            // attempting to switch to an already
            // active technique.
            return;
        }

        boolean passSwitch = isGeometryPass(name)
                || (technique != null && isGeometryPass(technique.getDef().getName()));
        technique = tech;
        tech.notifyTechniqueSwitched(passSwitch);

        // shader was changed
        sortingId = -1;
    }

    private boolean bindlessTextures;

    /**
     * Requests renderer-managed bindless sampling for this material. Default false;
     * runtime only, not serialized in j3o. Shader declarations still belong to the
     * material definition. No manual texture handles or GLSL source loading is needed.
     * Unsupported hardware and shader declarations keep conventional binding.
     * Vulkan can index individual material sampler2D, samplerCube, sampler2DArray,
     * sampler3D and sampler2DShadow uniforms in a shared device table. A shadow
     * sampler requires a depth texture with shadow comparison enabled. A
     * sampler2DArray reads layers of one texture. Arrays of sampler uniforms
     * remain subject to the selected renderer's ordinary declaration rules.
     * Custom technique logic keeps its own Shader and conventional bindings.
     * Table entries reference existing images and samplers without a pixel copy.
     * The context retires them with their backing resources after GPU completion.
     * Set -Djme.vulkan.bindlessTextures=false before startup to disable the
     * capability. New variants fall back when table capacity is insufficient.
     * The OpenGL cache owns immutable GPU snapshots of CPU-backed textures (up to
     * 256 snapshots / approximately 256 MiB), so enabling may add GPU memory use.
     * Source images/sampler state remain mutable; changes refresh snapshots.
     * Mark CPU pixel edits with image.setUpdateNeeded(). Unused snapshots expire
     * after 120 frames; renderer cleanup releases all while the context is current.
     * Call on the render thread (enqueue from other threads). Clone copies this
     * request; changing a source material inside GPU Scene requires its rebuild.
     * <pre>{@code
     * // 第一步：照常从 j3md 创建材质并设置贴图，无需自己加载 shader/句柄。
     * Material material = new Material(assetManager, "Common/MatDefs/Light/Lighting.j3md");
     * material.setTexture("DiffuseMap", assetManager.loadTexture("Textures/Terrain/BrickWall/BrickWall.jpg"));
     * // 同一材质也可以使用立方体贴图。类型由 j3md 和纹理共同指定。
     * TextureKey sky = new TextureKey("Textures/Sky/Bright/BrightSky.dds", true);
     * sky.setTextureTypeHint(Texture.Type.CubeMap);
     * material.setTexture("EnvMap", assetManager.loadTexture(sky));
     * material.setVector3("FresnelParams", new Vector3f(0.05f, 0.18f, 0.11f));
     * // 第二步：请求无绑定采样，不支持时自动保留普通纹理绑定与原着色逻辑。
     * material.setBindlessTextures(true);
     * // 第三步：关闭后恢复纹理单元；GPU Scene 是否启用与此独立。
     * material.setBindlessTextures(false);
     * // 第四步：GPU Scene 可统一设置它拥有的材质克隆，不修改原始资产。
     * pipeline.setBindlessTextures(true);
     * }</pre>
     * @param enabled whether to request bindless sampling
     */
    public void setBindlessTextures(boolean enabled) {
        bindlessTextures = enabled;
    }

    /** @return requested binding mode; the renderer can still fall back to texture units */
    public boolean isBindlessTextures() {
        return bindlessTextures;
    }

    static boolean isGeometryPass(String name) {
        return "PreShadow".equals(name) || TechniqueDef.SCENE_DEPTH.equals(name)
                || TechniqueDef.G_BUFFER.equals(name);
    }

    private void applyOverrides(Renderer renderer, Shader shader, SafeArrayList<MatParamOverride> overrides, BindUnits bindUnits, boolean bindless) {
        for (MatParamOverride override : overrides.getArray()) {
            VarType type = override.getVarType();

            MatParam paramDef = def.getMaterialParam(override.getName());

            if (paramDef == null || paramDef.getVarType() != type || !override.isEnabled()) {
                continue;
            }

            Uniform uniform = shader.getUniform(override.getPrefixedName());

            if (override.getValue() != null) {
                updateShaderMaterialParameter(renderer, type, shader, override, bindUnits, true, bindless, uniform);
            } else {
                uniform.clearValue();
            }
        }
    }

    private void updateShaderMaterialParameter(Renderer renderer, VarType type, Shader shader, MatParam param,
            BindUnits unit, boolean override, boolean bindless, Uniform cached) {
        if (type == VarType.UniformBufferObject || type == VarType.ShaderStorageBufferObject) {
            ShaderBufferBlock bufferBlock = shader.getBufferBlock(param.getPrefixedName());
            BufferObject bufferObject = (BufferObject) param.getValue();

            ShaderBufferBlock.BufferType btype;
            if (type == VarType.ShaderStorageBufferObject) {
                btype = ShaderBufferBlock.BufferType.ShaderStorageBufferObject;
                bufferBlock.setBufferObject(btype, bufferObject);
                renderer.setShaderStorageBufferObject(unit.bufferUnit, bufferObject); // TODO: probably not needed
            } else {
                btype = ShaderBufferBlock.BufferType.UniformBufferObject;
                bufferBlock.setBufferObject(btype, bufferObject);
                renderer.setUniformBufferObject(unit.bufferUnit, bufferObject); // TODO: probably not needed
            }
            unit.bufferUnit++;
        } else {
            Uniform uniform = cached != null ? cached : shader.getUniform(param.getPrefixedName());
            if (!override && uniform.isSetByCurrentMaterial())
                return;

            if (type.isTextureType() || type.isImageType()) {
                if (type.isTextureType() && technique.omitsTerrainDetailTexture(param.getName())) {
                    return;
                }
                try {
                    if (type.isTextureType()) {
                        unit.textureUnit = renderer.setTextureParameter(unit.textureUnit,
                                (Texture) param.getValue(), uniform, bindless);
                    } else {
                        renderer.setTextureImage(unit.textureUnit, (TextureImage) param.getValue());
                        uniform.setValue(VarType.Int, unit.textureUnit);
                        unit.textureUnit++;
                    }
                } catch (TextureUnitException ex) {
                    int numTexParams = unit.textureUnit + 1;
                    String message = "Too many texture parameters (" + numTexParams + ") assigned\n to " + this.toString();
                    throw new IllegalStateException(message);
                }
            } else {
                uniform.setValue(type, param.getValue());
            }
        }
    }

    private BindUnits updateShaderMaterialParameters(Renderer renderer, Shader shader,
                 SafeArrayList<MatParamOverride> worldOverrides, SafeArrayList<MatParamOverride> forcedOverrides, boolean bindless) {

        bindUnits.textureUnit = 0;
        bindUnits.bufferUnit = 0;

        if (worldOverrides != null) {
            applyOverrides(renderer, shader, worldOverrides, bindUnits, bindless);
        }
        if (forcedOverrides != null) {
            applyOverrides(renderer, shader, forcedOverrides, bindUnits, bindless);
        }

        MatParam[] inputs = technique.passParameters(shader);
        Uniform[] uniforms = inputs == null ? null : technique.passUniforms(shader);
        Technique.TerrainScalars scalars = uniforms == null ? null : technique.terrainScalars();
        if (scalars != null) {
            for (int i = 0; i < inputs.length; i++) {
                Uniform target = uniforms[i];
                Object scalar = scalars.values[i];
                if (scalar != null && target != null) {
                    if (!target.isSetByCurrentMaterial()) {
                        target.setValue(scalars.types[i], scalar);
                    }
                } else {
                    MatParam input = inputs[i];
                    updateShaderMaterialParameter(renderer, input.getVarType(), shader, input,
                            bindUnits, false, bindless, target);
                }
            }
            return bindUnits;
        }
        int count = inputs == null ? paramValues.size() : inputs.length;
        for (int i = 0; i < count; i++) {
            MatParam param = inputs == null ? paramValues.getValue(i) : inputs[i];
            Uniform destination = uniforms == null ? null : uniforms[i];
            VarType type = param.getVarType();
            if (destination != null && (type == VarType.Float || type == VarType.Int || type == VarType.Boolean)) {
                if (!destination.isSetByCurrentMaterial()) {
                    destination.setValue(type, param.getValue());
                }
            } else {
                updateShaderMaterialParameter(renderer, type, shader, param, bindUnits, false, bindless, destination);
            }
        }

        // TODO: HACKY HACK remove this when texture unit is handled by the uniform.
        return bindUnits;
    }

    private BindUnits updateShaderMaterialParameters(Renderer renderer, Shader shader,
            SafeArrayList<MatParamOverride> worldOverrides,
            SafeArrayList<MatParamOverride> forcedOverrides) {
        return updateShaderMaterialParameters(renderer, shader, worldOverrides, forcedOverrides, false);
    }

    private void updateRenderState(Geometry geometry, RenderManager renderManager, Renderer renderer, TechniqueDef techniqueDef) {
        RenderState finalRenderState;
        if (renderManager.getForcedRenderState() != null) {
            finalRenderState = mergedRenderState.copyFrom(renderManager.getForcedRenderState());
        } else if (techniqueDef.getRenderState() != null) {
            finalRenderState = mergedRenderState.copyFrom(RenderState.DEFAULT);
            finalRenderState = techniqueDef.getRenderState().copyMergedTo(additionalState, finalRenderState);
        } else {
            finalRenderState = mergedRenderState.copyFrom(RenderState.DEFAULT);
            finalRenderState = RenderState.DEFAULT.copyMergedTo(additionalState, finalRenderState);
        }
        // test if the face cull mode should be flipped before render
        if (finalRenderState.isFaceCullFlippable() && isNormalsBackward(geometry.getWorldScale())) {
            if (finalRenderState != mergedRenderState) {
                finalRenderState = mergedRenderState.copyFrom(finalRenderState);
            }
            finalRenderState.flipFaceCull();
        }
        renderer.prepareRenderState(finalRenderState);
    }

    /**
     * Returns true if the geometry world scale indicates that normals will be backward.
     *
     * @param scalar The geometry's world scale vector.
     * @return true if the normals are effectively backward; false otherwise.
     */
    private boolean isNormalsBackward(Vector3f scalar) {
        // count number of negative scalar vector components
        int n = 0;
        if (scalar.x < 0) n++;
        if (scalar.y < 0) n++;
        if (scalar.z < 0) n++;
        // An odd number of negative components means the normal vectors
        // are backward to what they should be.
        return n == 1 || n == 3;
    }

    /**
     * Preloads this material for the given render manager.
     * <p>
     * Preloading the material can ensure that when the material is first
     * used for rendering, there won't be any delay since the material has
     * been already been setup for rendering.
     * Probe-GI shaders use the supplied geometry's resolved mobility, just as a
     * real draw does. Static receivers specialize their existing lightmap path;
     * dynamic receivers and previous-bounce captures retain live probe sampling.
     * World overrides are applied before the render manager's forced overrides.
     * Call on the owning render thread with a current graphics context. Restore
     * temporary capture overrides after preloading and rendering that capture.
     * <pre>{@code
     * // 第一步：在渲染线程声明本轮捕获需要读取上一轮探针。
     * MatParamOverride bounce = new MatParamOverride(VarType.Boolean, "GiBakeBounce", true);
     * renderManager.addForcedMatParam(bounce);
     * try {
     *     // 第二步：预热同一组 Geometry 和覆盖参数，再执行捕获。
     *     material.preload(renderManager, geometry);
     *     renderManager.renderGeometry(geometry); // capture target/camera already configured
     * } finally {
     *     // 第三步：结束本轮捕获后恢复普通静态/动态接收策略。
     *     renderManager.removeForcedMatParam(bounce);
     * }
     * }</pre>
     *
     * @param renderManager The render manager to preload for
     * @param geometry to determine the applicable parameter overrides, if any
     */
    public void preload(RenderManager renderManager, Geometry geometry) {
        if (technique == null) {
            selectTechnique(TechniqueDef.DEFAULT_TECHNIQUE_NAME, renderManager);
        }
        TechniqueDef techniqueDef = technique.getDef();
        Renderer renderer = renderManager.getRenderer();
        EnumSet<Caps> rendererCaps = renderer.getCaps();

        if (techniqueDef.isNoRender()) {
            return;
        }
        // Get world overrides
        SafeArrayList<MatParamOverride> overrides = geometry.getWorldMatParamOverrides();
        SafeArrayList<MatParamOverride> forcedOverrides = renderManager.getForcedMatParams();

        Shader shader = technique.makeCurrent(renderManager, overrides, forcedOverrides,
                null, rendererCaps, geometry);
        clearUniformsSetByCurrent(shader);
        updateShaderMaterialParameters(renderer, shader, overrides, forcedOverrides);
        resetUniformsNotSetByCurrent(shader);
        // Preload has no subsequent draw to consume deferred shader preparation.
        renderManager.getRenderer().setShader(shader);
    }

    private void clearUniformsSetByCurrent(Shader shader) {
        ListMap<String, Uniform> uniforms = shader.getUniformMap();
        int size = uniforms.size();
        for (int i = 0; i < size; i++) {
            Uniform u = uniforms.getValue(i);
            u.clearSetByCurrentMaterial();
        }
    }

    private void resetUniformsNotSetByCurrent(Shader shader) {
        ListMap<String, Uniform> uniforms = shader.getUniformMap();
        int size = uniforms.size();
        for (int i = 0; i < size; i++) {
            Uniform u = uniforms.getValue(i);
            if (!u.isSetByCurrentMaterial()) {
                if (u.getName().charAt(0) != 'g') {
                    // Don't reset world globals!
                    // The benefits gained from this are very minimal
                    // and cause lots of matrix -> FloatBuffer conversions.
                    u.clearValue();
                }
            }
        }
    }

    /**
     * Dispatches a compute-only material technique using ordinary material parameters,
     * defines, textures and buffer blocks. No geometry, lights or raster state are
     * applied. Select a named compute technique first if it is not Default.
     * Uses Renderer.dispatchCompute; FG users must still declare ResourceAccess.
     * Call on the renderer's owning thread. Requires Caps.ComputeShader (or the
     * historical OpenGL43 capability); Vulkan does not require an OpenGL context.
     * Dispatch does not wait for GPU completion or publish writes to later reads.
     * <pre>{@code
     * // 第一步：j3md 中声明 ComputeShader GLSL430: Shaders/MyCompute.comp。
     * // 参数声明 Boolean Increment、ShaderStorageBufferObject Values；GLSL 用 m_Increment/m_Values。
     * Material compute = new Material(assetManager, "Materials/MyCompute.j3md");
     * // 第二步：按普通材质设置参数，不需要上层取 Shader/绑定 GL buffer。
     * compute.setBoolean("Increment", true);
     * compute.setShaderStorageBufferObject("Values", buffer);
     * // 第三步：在 FG Pass 内提交工作组数；不是线程总数。
     * compute.dispatchCompute(renderManager, 1, 1, 1);
     * // Pass 声明 .write(handle, ResourceAccess.STORAGE_BUFFER) 供 FG 自动同步。
     * // 第四步：在 FG 外使用时，显式发布到下一次存储缓冲读取。
     * renderManager.getRenderer().resourceBarrier(RGIBarrier.STORAGE_BUFFER);
     * // buffer 保持存活至 GPU 完成；CPU 读回使用 renderer.readBufferData。
     * }</pre>
     * @param renderManager current rendering context
     * @param groupsX workgroup count X
     * @param groupsY workgroup count Y
     * @param groupsZ workgroup count Z
     */
    public void dispatchCompute(RenderManager renderManager, int groupsX, int groupsY, int groupsZ) {
        Renderer renderer = renderManager.getRenderer();
        if (!renderer.getCaps().contains(Caps.ComputeShader) && !renderer.getCaps().contains(Caps.OpenGL43)) {
            throw new UnsupportedOperationException("Compute materials require a compute-capable backend");
        }
        if (groupsX < 1 || groupsY < 1 || groupsZ < 1
                || groupsX > 65535 || groupsY > 65535 || groupsZ > 65535) {
            throw new IllegalArgumentException("Compute group counts outside portable limits");
        }
        if (technique == null) {
            selectTechnique(TechniqueDef.DEFAULT_TECHNIQUE_NAME, renderManager);
        }
        TechniqueDef definition = technique.getDef();
        if (definition.getShaderProgramNamesView().size() != 1
                || !definition.getShaderProgramNamesView().containsKey(Shader.ShaderType.Compute)) {
            throw new IllegalStateException("Select a compute-only technique before dispatch");
        }
        Shader shader = technique.makeCurrent(renderManager, null, renderManager.getForcedMatParams(),
                null, renderer.getCaps());
        clearUniformsSetByCurrent(shader);
        renderManager.updateUniformBindings(shader);
        updateShaderMaterialParameters(renderer, shader, null, renderManager.getForcedMatParams());
        resetUniformsNotSetByCurrent(shader);
        renderer.prepareShader(shader);
        renderer.dispatchCompute(groupsX, groupsY, groupsZ);
    }

    /**
     * Called by {@link RenderManager} to render the geometry by
     * using this material.
     * Static probe-GI receivers select a cached shader specialization without
     * changing this material. Mobility changes select the matching shader on the
     * next draw; previous-bounce captures retain the complete probe shader.
     * <p>
     * The material is rendered as follows:
     * <ul>
     * <li>Determine which technique to use to render the material -
     * either what the user selected via
     * {@link #selectTechnique(java.lang.String, com.jme3.renderer.RenderManager)
     * Material.selectTechnique()},
     * or the first default technique that the renderer supports
     * (based on the technique's {@link TechniqueDef#getRequiredCaps() requested rendering capabilities})<ul>
     * <li>If the technique has been changed since the last frame, then it is notified via
     * {@link Technique#makeCurrent(com.jme3.renderer.RenderManager, com.jme3.util.SafeArrayList, com.jme3.util.SafeArrayList, com.jme3.light.LightList, java.util.EnumSet)
     * Technique.makeCurrent()}.
     * If the technique wants to use a shader to render the model, it should load it at this part -
     * the shader should have all the proper defines as declared in the technique definition,
     * including those that are bound to material parameters.
     * The technique can re-use the shader from the last frame if
     * no changes to the defines occurred.</li></ul>
     * <li>Set the {@link RenderState} to use for rendering. The render states are
     * applied in this order (later RenderStates override earlier RenderStates):<ol>
     * <li>{@link TechniqueDef#getRenderState() Technique Definition's RenderState}
     * - i.e. specific RenderState that is required for the shader.</li>
     * <li>{@link #getAdditionalRenderState() Material Instance Additional RenderState}
     * - i.e. ad-hoc RenderState set per model</li>
     * <li>{@link RenderManager#getForcedRenderState() RenderManager's Forced RenderState}
     * - i.e. RenderState requested by a {@link com.jme3.post.SceneProcessor} or
     * post-processing filter.</li></ol>
     * <li>If the technique uses a shader, then the uniforms of the shader must be updated.<ul>
     * <li>Uniforms bound to material parameters are updated based on the current material parameter values.</li>
     * <li>Uniforms bound to world parameters are updated from the RenderManager.
     * Internally {@link UniformBindingManager} is used for this task.</li>
     * <li>Uniforms bound to textures will cause the texture to be uploaded as necessary.
     * The uniform is set to the texture unit where the texture is bound.</li></ul>
     * <li>If the technique uses a shader, the model is then rendered according
     * to the lighting mode specified on the technique definition.<ul>
     * <li>{@link LightMode#SinglePass single pass light mode} fills the shader's light uniform arrays
     * with the first 4 lights and renders the model once.</li>
     * <li>{@link LightMode#MultiPass multi pass light mode} light mode renders the model multiple times,
     * for the first light it is rendered opaque, on subsequent lights it is
     * rendered with {@link BlendMode#AlphaAdditive alpha-additive} blending and depth writing disabled.</li>
     * </ul>
     * <li>For techniques that do not use shaders,
     * fixed function OpenGL is used to render the model (see {@link com.jme3.renderer.opengl.GLRenderer} interface):<ul>
     * <li>OpenGL state that is bound to material parameters is updated. </li>
     * <li>The texture set on the material is uploaded and bound.
     * Currently only 1 texture is supported for fixed function techniques.</li>
     * <li>If the technique uses lighting, then OpenGL lighting state is updated
     * based on the light list on the geometry, otherwise OpenGL lighting is disabled.</li>
     * <li>The mesh is uploaded and rendered.</li>
     * </ul>
     * </ul>
     *
     * @param geometry The geometry to render
     * @param lights Presorted and filtered light list to use for rendering
     * @param renderManager The render manager requesting the rendering
     */
    public void render(Geometry geometry, LightList lights, RenderManager renderManager) {
        if (technique == null) {
            selectTechnique(TechniqueDef.DEFAULT_TECHNIQUE_NAME, renderManager);
        }

        TechniqueDef techniqueDef = technique.getDef();
        Renderer renderer = renderManager.getRenderer();
        EnumSet<Caps> rendererCaps = renderer.getCaps();

        if (techniqueDef.isNoRender()) {
            return;
        }

        // Apply render state
        updateRenderState(geometry, renderManager, renderer, techniqueDef);

        // Get world overrides
        SafeArrayList<MatParamOverride> overrides = geometry.getWorldMatParamOverrides();

        // Select shader to use
        Shader shader = technique.makeCurrent(renderManager, overrides, renderManager.getForcedMatParams(),
                lights, rendererCaps, geometry, mergedRenderState.getBlendMode());
        boolean bindless = false;
        var direct = def.supportsBakedDirect() ? geometry.getResidentDirectLightmap() : null;
        if (direct == null && (bindlessTextures || (geometry.usesResidentProbeLightmap()
                && renderManager.isGpuSceneBindlessEnabled()))) {
            // The same selectors that can safely use a derived GI shader can
            // use an indexed variant. Custom selectors may own private uniforms.
            boolean indexed = rendererCaps.contains(Caps.BindlessTextureIndices);
            if (!indexed || Technique.supportsStaticGiLogic(technique.getDef().getLogic())) {
                Shader variant = renderer.getBindlessShader(shader);
                bindless = !indexed && variant != shader;
                shader = variant;
            }
        }

        if (direct != null) {
            Vector4f indices = new Vector4f(-1, -1, -1, -1);
            int count = direct.getDirectBandCount();
            Uniform directions = shader.getUniform("g_BakedDirectDirections");
            directions.setVector4Length(4);
            for (int band = 0; band < count; band++) {
                String id = direct.getDirectShadowId(band);
                Light light = renderManager.findBakedDirectLight(id);
                if (light instanceof com.jme3.light.DirectionalLight) {
                    Vector3f direction = ((com.jme3.light.DirectionalLight) light).getDirection();
                    directions.setVector4InArray(-direction.x, -direction.y, -direction.z,
                            direct.usesDirectionalDirectBands() ? 2f : 1f, band);
                    indices.set(band, renderManager.getBakedShadowLightIndex(id));
                } else {
                    directions.setVector4InArray(0, 0, 0, 0, band);
                }
            }
            shader.getUniform("g_BakedDirectIndices").setValue(VarType.Vector4, indices);
            shader.getUniform("g_BakedDirectLayout").setValue(VarType.Vector2,
                    new Vector2f(count, 0.5f / direct.getDirectTexture().getImage().getHeight()));
        }

        // Delegate rendering to the technique
        com.jme3.renderer.queue.RenderQueue.ShadowMode shadowMode = geometry.getShadowMode();
        shader.getUniform("g_ShadowReceive").setValue(VarType.Boolean,
                shadowMode == com.jme3.renderer.queue.RenderQueue.ShadowMode.Receive
                || shadowMode == com.jme3.renderer.queue.RenderQueue.ShadowMode.CastAndReceive);
        if (def.supportsProbeGi()) {
            Uniform staticReceiver = shader.getUniform("g_GiStaticReceiver");
            if (staticReceiver.getLocation() != ShaderVariable.LOC_NOT_DEFINED) {
                staticReceiver.setValue(VarType.Boolean, geometry.getMobility() == Mobility.Static);
            }
        }
        // A rolling probe field can move or be replaced without a material or light change.
        if (!bindless && this == geometry.getMaterial() && !technique.usesForwardSdfGi()
                && renderer.renderRetainedMaterial(geometry, lights, renderManager, shader)) {
            return;
        }

        // Set uniform bindings
        renderManager.updateUniformBindings(shader);

        // A backend may retain stable inputs; dynamic technique/light work below
        // still runs after shader selection on the rendering owner thread.
        BindUnits units = bindUnits;
        if (bindless || this != geometry.getMaterial()
                || !renderer.prepareRetainedMaterial(geometry, renderManager, shader, units)) {
            clearUniformsSetByCurrent(shader);
            units = updateShaderMaterialParameters(renderer, shader, overrides, renderManager.getForcedMatParams(), bindless);
            resetUniformsNotSetByCurrent(shader);
            if (!bindless && this == geometry.getMaterial()) {
                renderer.materialInputsPrepared(shader, units);
            }
        }
        com.jme3.environment.EnvironmentLighting.bind(shader, this, lights, renderer, units);
        renderer.materialLightingPrepared(shader, units);
        technique.render(renderManager, shader, geometry, lights, units);
        renderer.materialDrawCompleted(shader);
    }

    /**
     * Called by {@link RenderManager} to render the geometry by
     * using this material.
     *
     * Note that this version of the render method
     * does not perform light filtering.
     *
     * @param geom The geometry to render
     * @param rm The render manager requesting the rendering
     */
    public void render(Geometry geom, RenderManager rm) {
        render(geom, geom.getWorldLightList(), rm);
    }

    @Override
    public String toString() {
        return "Material[name=" + name +
                ", def=" + (def != null ? def.getName() : null) +
                ", tech=" + (technique != null && technique.getDef() != null ? technique.getDef().getName() : null) +
                "]";
    }

    @Override
    public void write(JmeExporter ex) throws IOException {
        OutputCapsule oc = ex.getCapsule(this);
        oc.write(def.getAssetName(), "material_def", null);
        oc.write(additionalState, "render_state", null);
        oc.write(transparent, "is_transparent", false);
        if (isOpaqueMasked != null) {
            oc.write(isOpaqueMasked ? "On" : "Off", "is_opaque_masked", null);
        }
        oc.write(receivesShadows, "receives_shadows", false);
        oc.write(name, "name", null);
        oc.writeStringSavableMap(paramValues, "parameters", null);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void read(JmeImporter im) throws IOException {
        inputsChanged();
        sortingTextures = null;
        sortingId = -1;
        InputCapsule ic = im.getCapsule(this);

        name = ic.readString("name", null);
        additionalState = (RenderState) ic.readSavable("render_state", null);
        transparent = ic.readBoolean("is_transparent", false);
        String discard = ic.readString("is_opaque_masked", null);
        isOpaqueMasked = discard == null ? null : "On".equals(discard);
        receivesShadows = ic.readBoolean("receives_shadows", false);

        // Load the material def
        String defName = ic.readString("material_def", null);
        HashMap<String, MatParam> params = (HashMap<String, MatParam>) ic.readStringSavableMap("parameters", null);

        boolean enableVertexColor = false;
        boolean separateTexCoord = false;
        boolean applyDefaultValues = false;
        boolean guessRenderStateApply = false;

        int ver = ic.getSavableVersion(Material.class);
        if (ver < 1) {
            applyDefaultValues = true;
        }
        if (ver < 2) {
            guessRenderStateApply = true;
        }
        if (im.getFormatVersion() == 0) {
            // Enable compatibility with old models
            if (defName.equalsIgnoreCase("Common/MatDefs/Misc/VertexColor.j3md")) {
                // Using VertexColor, switch to Unshaded and set VertexColor=true
                enableVertexColor = true;
                defName = "Common/MatDefs/Misc/Unshaded.j3md";
            } else if (defName.equalsIgnoreCase("Common/MatDefs/Misc/SimpleTextured.j3md")
                    || defName.equalsIgnoreCase("Common/MatDefs/Misc/SolidColor.j3md")) {
                // Using SimpleTextured/SolidColor, just switch to Unshaded
                defName = "Common/MatDefs/Misc/Unshaded.j3md";
            } else if (defName.equalsIgnoreCase("Common/MatDefs/Misc/WireColor.j3md")) {
                // Using WireColor, set wireframe render state = true and use Unshaded
                getAdditionalRenderState().setWireframe(true);
                defName = "Common/MatDefs/Misc/Unshaded.j3md";
            } else if (defName.equalsIgnoreCase("Common/MatDefs/Misc/Unshaded.j3md")) {
                // Uses unshaded, ensure that the proper param is set
                MatParam value = params.get("SeperateTexCoord");
                if (value != null && ((Boolean) value.getValue()) == true) {
                    params.remove("SeperateTexCoord");
                    separateTexCoord = true;
                }
            }
            assert applyDefaultValues && guessRenderStateApply;
        }

        def = im.getAssetManager().loadAsset(new AssetKey<MaterialDef>(defName));
        giBindingsRevision = -1;
        giReceiverState = null;
        paramValues = new ListMap<String, MatParam>();

        // load the textures and update nextTexUnit
        for (Map.Entry<String, MatParam> entry : params.entrySet()) {
            MatParam param = entry.getValue();
            if (param instanceof MatParamTexture) {
                MatParamTexture texVal = (MatParamTexture) param;
                // the texture failed to load for this param
                // do not add to param values
                if (texVal.getTextureValue() == null || texVal.getTextureValue().getImage() == null) {
                    continue;
                }
                checkTextureParamColorSpace(texVal.getName(), texVal.getTextureValue());
            }

            if (im.getFormatVersion() == 0 && param.getName().startsWith("m_")) {
                // Ancient version of jME3 ...
                param.setName(param.getName().substring(2));
            }

            if (def.getMaterialParam(param.getName()) == null) {
                logger.log(Level.WARNING, "The material parameter is not defined: {0}. Ignoring..",
                                          param.getName());
            } else {
                checkSetParam(param.getVarType(), param.getName());
                param.owner = this;
                paramValues.put(param.getName(), param);
            }
        }

        if (applyDefaultValues) {
            // compatibility with old versions where default vars were not available
            for (MatParam param : def.getMaterialParams()) {
                if (param.getValue() != null && paramValues.get(param.getName()) == null) {
                    setParam(param.getName(), param.getVarType(), param.getValue());
                }
            }
        }
        if (guessRenderStateApply && additionalState != null) {
            // Try to guess values of "apply" render state based on defaults
            // if value != default then set apply to true
            additionalState.applyPolyOffset = additionalState.offsetEnabled;
            additionalState.applyBlendMode = additionalState.blendMode != BlendMode.Off;
            additionalState.applyColorWrite = !additionalState.colorWrite;
            additionalState.applyCullMode = additionalState.cullMode != FaceCullMode.Back;
            additionalState.applyDepthTest = !additionalState.depthTest;
            additionalState.applyDepthWrite = !additionalState.depthWrite;
            additionalState.applyStencilTest = additionalState.stencilTest;
            additionalState.applyWireFrame = additionalState.wireframe;
        }
        if (enableVertexColor) {
            setBoolean("VertexColor", true);
        }
        if (separateTexCoord) {
            setBoolean("SeparateTexCoord", true);
        }
    }
}
