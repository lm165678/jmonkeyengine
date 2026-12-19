/*
 * Copyright (c) 2009-2021 jMonkeyEngine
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
package com.jme3.light;

import com.jme3.bounding.BoundingBox;
import com.jme3.bounding.BoundingSphere;
import com.jme3.export.*;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.Camera;
import com.jme3.scene.Spatial;
import com.jme3.scene.Mobility;
import com.jme3.util.TempVars;
import java.io.IOException;

/**
 * Abstract class for representing a light source.
 * <p>
 * All light source types have a color.
 */
public abstract class Light implements Savable, Cloneable {

    /**
     * Describes the light type.
     */
    public enum Type {

        /**
         * Directional light
         * 
         * @see DirectionalLight
         */
        Directional(0),
        
        /**
         * Point light
         * 
         * @see PointLight
         */
        Point(1),
        
        /**
         * Spot light.
         * 
         * @see SpotLight
         */
        Spot(2),
        
        /**
         * Ambient light
         * 
         * @see AmbientLight
         */
        Ambient(3),
        
        /**
         * Light probe
         * @see LightProbe
         */
        Probe(4),

        /** Distant sky radiance, independent of local reflection selection. */
        Sky(5);
                

        private final int typeId;

        Type(int type){
            this.typeId = type;
        }

        /**
         * Returns an index for the light type
         * @return an index for the light type
         */
        public int getId(){
            return typeId;
        }
    }

    protected ColorRGBA color = new ColorRGBA(ColorRGBA.White);
    private float intensity = 1f;
    
    /**
     * Used in LightList for caching the distance 
     * to the owner spatial. Should be reset after the sorting.
     */
    protected transient float lastDistance = -1;

    protected boolean enabled = true;

    private boolean castShadow = true;
    private boolean contactShadows;
    private float sourceRadius;
    private float sourceAngle;
    private float angularRadius;

    /** @return local emitter radius in world units, zero by default */
    public float getSourceRadius() {
        return sourceRadius;
    }

    /**
     * Broadens direct PBR highlights only. Update on the application thread.
     * <pre>
     * // 第一步：为点光或聚光设置世界空间半径。
     * point.setSourceRadius(0.05f);
     * // 第二步：为方向光设置完整角直径，设零恢复原高光。
     * sun.setSourceAngle(0.53f);
     * sun.setSourceAngle(0f);
     * </pre>
     * @param radius finite nonnegative world radius, zero restores point highlights
     */
    public void setSourceRadius(float radius) {
        if (!Float.isFinite(radius) || radius < 0f) {
            throw new IllegalArgumentException("Invalid source radius");
        }
        sourceRadius = radius;
    }

    /** @return full directional light diameter in degrees */
    public float getSourceAngle() {
        return sourceAngle;
    }

    /** See {@link #setSourceRadius(float)} for usage on the application thread.
     * @param degrees full angular diameter in [0,180], zero by default
     */
    public void setSourceAngle(float degrees) {
        if (!Float.isFinite(degrees) || degrees < 0f || degrees > 180f) {
            throw new IllegalArgumentException("Invalid source angle");
        }
        sourceAngle = degrees;
        angularRadius = (float) Math.sin(Math.toRadians(degrees * 0.5));
    }

    /** @return packed PBR source size, sine of half angle or world radius */
    public float getPackedSourceSize() {
        return getType() == Type.Directional ? angularRadius : sourceRadius;
    }
    private com.jme3.shadow.LightShadowSettings shadowSettings = new com.jme3.shadow.LightShadowSettings();

    /** 
     * The light name. 
     */
    protected String name;
    protected boolean global = false;
    
    boolean frustumCheckNeeded = true;
    boolean intersectsFrustum  = false;

    protected Light() {
    }


    protected Light(boolean global) {
        this.global = global;
    }
    
    protected Light(ColorRGBA color, boolean global) {
        setColor(color);
        this.global = global;
    }

    protected Light(ColorRGBA color) {
        setColor(color);
    }


    /**
     * Returns true if this light affects the entire tree from the root node,
     * otherwise returns false, meaning it only affects the children of the node
     * in which it is attached.
     * @return true if the light is global, otherwise false.
     */
    public boolean isGlobal() {
        return global;
    }

    /**
     * Returns the editable base color of the light.
     * 
     * @return The color of the light.
     */
    public ColorRGBA getColor() {
        return color;
    }

    /** Returns the multiplier for the light's linear RGB or sky radiance. Defaults to one. */
    public float getIntensity() {
        return intensity;
    }

    /**
     * Changes light output without changing its base color. Directional, point,
     * spot and ambient lighting scale linear RGB. The value is serialized and
     * older assets use 1. Change it on the render thread when the light is in use.
     * <pre>{@code
     * // 第一步：设定灯光颜色并添加到场景。
     * PointLight light = new PointLight();
     * light.setColor(new ColorRGBA(1f, 0.8f, 0.6f, 1f));
     * rootNode.addLight(light);
     * // 第二步：把亮度放大三倍，颜色和照射范围保持原样。
     * light.setIntensity(3f);
     * // 第三步：设置为 1 恢复原始亮度，或者设为 0 停止贡献光照。
     * light.setIntensity(1f);
     * }</pre>
     *
     * @param intensity finite, nonnegative linear multiplier
     * @throws IllegalArgumentException if the multiplier is negative or nonfinite
     */
    public void setIntensity(float intensity) {
        if (!Float.isFinite(intensity) || intensity < 0f) {
            throw new IllegalArgumentException("Light intensity must be finite and nonnegative.");
        }
        this.intensity = intensity;
    }

    /**
     * Writes the base RGB scaled by intensity to a caller-owned color. Alpha
     * is copied unchanged. Use this when packing light colors for a renderer.
     *
     * @param store destination, or null to allocate a color
     * @return the calculated color
     */
    public ColorRGBA getEffectiveColor(ColorRGBA store) {
        ColorRGBA base = getColor();
        ColorRGBA result = store == null || store == base ? new ColorRGBA() : store;
        float scale = getIntensity();
        return result.set(base.r * scale, base.g * scale, base.b * scale, base.a);
    }

    /**
     * This method sets the light name.
     * 
     * @param name the light name
     */
    public void setName(String name) {
        this.name = name;
    }

    /**
     * Return the light name.
     * 
     * @return the light name
     */
    public String getName() {
        return name;
    }

    /*
    public void setLastDistance(float lastDistance){
        this.lastDistance = lastDistance;
    }

    public float getLastDistance(){
        return lastDistance;
    }
    */

    /**
     * Sets the light color.
     * 
     * @param color the light color.
     */
    public void setColor(ColorRGBA color){
        this.color.set(color);
    }


    /**
     * Returns true if this light is enabled.
     * @return true if enabled, otherwise false.
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Set to false in order to disable a light and have it filtered out from being included in rendering.
     *
     * @param enabled true to enable and false to disable the light.
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /**
     * Scene-owned shadow settings, serialized with this light and cloned independently.
     * Defaults: 512 pixels, three directional cascades and 3x3 PCF. Change on the
     * render thread before drawing. Viewport overrides take precedence; clearSettings
     * restores these preferences. Ambient/probe lights do not create shadow maps.
     * Legacy shadow processors keep their own settings.
     * <pre>{@code
     * // 第一步：光源配置随场景保存。
     * sun.getShadowSettings().setMapSize(1024);
     * sun.getShadowSettings().setCascadeCount(4);
     * sun.getShadowSettings().setFilterRadius(2);
     * // 第二步：临时视口覆盖不会修改场景配置。
     * renderManager.getShadowManager(viewPort).getSettings(sun).setMapSize(512);
     * // 第三步：恢复光源自身配置。
     * renderManager.getShadowManager(viewPort).clearSettings(sun);
     * }</pre>
     * @return mutable scene-owned settings
     */
    public com.jme3.shadow.LightShadowSettings getShadowSettings() {
        return shadowSettings;
    }

    /**
     * Returns the serialized shadow-casting preference, initially true. Ambient
     * lights and reflection probes do not produce shadow maps, regardless of this
     * preference. This flag does not allocate shadow resources by itself.
     *
     * @return whether shadow casting is requested
     */
    public boolean isCastShadow() {
        return castShadow;
    }

    /**
     * Sets the scene-owned shadow preference without disabling illumination.
     * Viewport shadow policies may additionally disable shadow casting. Change
     * this on the application render thread, or through Application.enqueue().
     * Older assets without this field default to true; cloning preserves it.
     * Built-in ShadowRenderer and ShadowFilter implementations also honor this
     * flag, retaining their resources for re-enabling. Custom processors must
     * explicitly honor it. The built-in viewport pipeline discovers enabled
     * directional, point and spot lights automatically through ShadowManager;
     * this setter does not install a legacy processor or allocate GPU resources.
     *
     * <pre>{@code
     * // 第一步：创建光源，默认请求投影。
     * DirectionalLight sun = new DirectionalLight();
     * rootNode.addLight(sun);
     * // 第二步：关闭投影，但保留照明；此设置随场景保存。
     * sun.setCastShadow(false);
     * // 第三步：重新允许投影，实际资源由视口阴影路径管理。
     * sun.setCastShadow(true);
     * }</pre>
     *
     * @param castShadow true to request shadows, false to disable them
     */
    public void setCastShadow(boolean castShadow) {
        this.castShadow = castShadow;
    }

    /** Returns this light's screen-space contact shadow preference, off by default. */
    public boolean isContactShadows() {
        return contactShadows;
    }

    /**
     * Opts a directional, point or spot light into ScreenSpaceShadowFilter.
     * Independent of shadow map allocation. Set on the render thread.
     * <pre>{@code
     * // 第一步：将 ScreenSpaceShadowFilter 加到视口的 FPP。
     * fpp.addFilter(new com.jme3.renderer.deferred.ScreenSpaceShadowFilter());
     * // 第二步：对接收阴影的表面启用这盏灯的接触阴影。
     * floor.setShadowMode(com.jme3.renderer.queue.RenderQueue.ShadowMode.Receive);
     * sun.setContactShadows(true);
     * // 第三步：调用 sun.setContactShadows(false) 只关闭这盏灯的接触阴影。
     * }</pre>
     * @param enabled whether to trace short screen-space shadows
     */
    public void setContactShadows(boolean enabled) {
        contactShadows = enabled;
    }

    public boolean isFrustumCheckNeeded() {
      return frustumCheckNeeded;
    }

    public void setFrustumCheckNeeded(boolean frustumCheckNeeded) {
      this.frustumCheckNeeded = frustumCheckNeeded;
    }

    public boolean isIntersectsFrustum() {
      return intersectsFrustum;
    }

    public void setIntersectsFrustum(boolean intersectsFrustum) {
      this.intersectsFrustum = intersectsFrustum;
    }
    
    /**
     * Determines if the light intersects with the given bounding box.
     * <p>
     * For non-local lights, such as {@link DirectionalLight directional lights},
     * {@link AmbientLight ambient lights}, or {@link PointLight point lights}
     * without influence radius, this method should always return true.
     * 
     * @param box The box to check intersection against.
     * @param vars TempVars in case it is needed.
     * 
     * @return True if the light intersects the box, false otherwise.
     */
    public abstract boolean intersectsBox(BoundingBox box, TempVars vars);
    
    /**
     * Determines if the light intersects with the given bounding sphere.
     * <p>
     * For non-local lights, such as {@link DirectionalLight directional lights},
     * {@link AmbientLight ambient lights}, or {@link PointLight point lights}
     * without influence radius, this method should always return true.
     * 
     * @param sphere The sphere to check intersection against.
     * @param vars TempVars in case it is needed.
     * 
     * @return True if the light intersects the sphere, false otherwise.
     */
    public abstract boolean intersectsSphere(BoundingSphere sphere, TempVars vars);

    /**
     * Determines if the light intersects with the given camera frustum.
     * 
     * For non-local lights, such as {@link DirectionalLight directional lights},
     * {@link AmbientLight ambient lights}, or {@link PointLight point lights}
     * without influence radius, this method should always return true.
     * 
     * @param camera The camera frustum to check intersection against.
     * @param vars TempVars in case it is needed.
     * @return True if the light intersects the frustum, false otherwise.
     */
    public abstract boolean intersectsFrustum(Camera camera, TempVars vars);
    
    @Override
    public Light clone(){
        try {
            Light l = (Light) super.clone();
            l.color = color.clone();
            l.shadowSettings = shadowSettings.clone();
            return l;
        } catch (CloneNotSupportedException ex) {
            throw new AssertionError();
        }
    }

    @Override
    public void write(JmeExporter ex) throws IOException {
        OutputCapsule oc = ex.getCapsule(this);
        oc.write(color, "color", null);
        oc.write(intensity, "intensity", 1f);
        oc.write(volumetricScatteringIntensity, "volumetricScatteringIntensity", 1f);
        oc.write(castVolumetricShadow, "castVolumetricShadow", false);
        oc.write(enabled, "enabled", true);
        oc.write(sourceAngle, "sourceAngle", 0f);
        oc.write(sourceRadius, "sourceRadius", 0f);
        oc.write(contactShadows, "contactShadows", false);
        oc.write(castShadow, "castShadow", true);
        oc.write(shadowSettings, "shadowSettings", null);
        oc.write(name, "name", null);
        oc.write(global, "global", false);
        oc.write(mobility, "mobility", Mobility.Static);
    }

    @Override
    public void read(JmeImporter im) throws IOException {
        InputCapsule ic = im.getCapsule(this);
        color = (ColorRGBA) ic.readSavable("color", null);
        float storedIntensity = ic.readFloat("intensity", 1f);
        intensity = Float.isFinite(storedIntensity) && storedIntensity >= 0f ? storedIntensity : 1f;
        float scattering = ic.readFloat("volumetricScatteringIntensity", 1f);
        volumetricScatteringIntensity = Float.isFinite(scattering) && scattering >= 0f ? scattering : 1f;
        castVolumetricShadow = ic.readBoolean("castVolumetricShadow", false);
        enabled = ic.readBoolean("enabled", true);
        setSourceAngle(ic.readFloat("sourceAngle", 0f));
        setSourceRadius(ic.readFloat("sourceRadius", 0f));
        contactShadows = ic.readBoolean("contactShadows", false);
        castShadow = ic.readBoolean("castShadow", true);
        shadowSettings = (com.jme3.shadow.LightShadowSettings) ic.readSavable("shadowSettings",
                new com.jme3.shadow.LightShadowSettings());
        name = ic.readString("name", null);
        global = ic.readBoolean("global", false);
        setMobility(ic.readEnum("mobility", Mobility.class, Mobility.Static));
    }

    private Mobility mobility = Mobility.Static;
    private float volumetricScatteringIntensity = 1f;
    private boolean castVolumetricShadow;

    /**
     * Scales this direct light's contribution to fog. The default is one;
     * zero leaves surface lighting intact and skips the light in the fog pass.
     * Update on the application thread. Applies to directional, point and spot lights.
     * <pre>{@code
     * // 第一步：在 WorldSettings 启用体积雾并设置介质密度。
     * // 第二步：按灯调整体积散射，表面照明继续使用原有强度。
     * spot.setVolumetricScatteringIntensity(0.6f);
     * // 第三步：需要遮挡时使用该灯自己的托管阴影图。
     * spot.setCastVolumetricShadow(true);
     * }</pre>
     * @param intensity finite nonnegative scale applied only in fog
     */
    public void setVolumetricScatteringIntensity(float intensity) {
        if (!Float.isFinite(intensity) || intensity < 0f) {
            throw new IllegalArgumentException("Volumetric scattering intensity must be finite and nonnegative");
        }
        volumetricScatteringIntensity = intensity;
    }

    /** @return this light's volumetric scattering scale */
    public float getVolumetricScatteringIntensity() {
        return volumetricScatteringIntensity;
    }

    /**
     * Requests geometric occlusion from this light's managed shadow map in fog.
     * Defaults to false. A light with no available managed map still illuminates fog.
     * This flag does not enable, allocate or change surface shadow maps.
     * @param cast whether fog should sample this light's managed shadow map
     */
    public void setCastVolumetricShadow(boolean cast) {
        castVolumetricShadow = cast;
    }

    /** @return whether this light requests volumetric shadow sampling */
    public boolean isCastVolumetricShadow() {
        return castVolumetricShadow;
    }

    /**
     * Records the light's motion policy on the scene's owning thread.
     * Old and newly created lights default to Static.
     * <pre>{@code
     * // 第一步：声明会移动的灯为动态。
     * flashlight.setMobility(Mobility.Dynamic);
     * // 第二步：仅原地转向的灯可设为局部动态。
     * flashlight.setMobility(Mobility.LocalDynamic);
     * // 第三步：固定后恢复静态。
     * flashlight.setMobility(Mobility.Static);
     * }</pre>
     * @param mobility motion policy; Inherit resolves to Static for a shared light
     */
    public void setMobility(Mobility mobility) {
        java.util.Objects.requireNonNull(mobility);
        this.mobility = mobility == Mobility.Inherit ? Mobility.Static : mobility;
    }

    /** @return the light's authored motion policy */
    public Mobility getMobility() {
        return mobility;
    }

    /**
     * Used internally to compute the last distance value.
     *
     * @param owner the Spatial whose distance is to be determined
     */
    protected abstract void computeLastDistance(Spatial owner);
    
    /**
     * Returns the light type
     * 
     * @return the light type
     * 
     * @see Type
     */
    public abstract Type getType();

}
