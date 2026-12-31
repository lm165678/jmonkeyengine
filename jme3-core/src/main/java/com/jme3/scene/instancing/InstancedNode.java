/*
 * Copyright (c) 2014-2023 jMonkeyEngine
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
package com.jme3.scene.instancing;

import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.material.MatParam;
import com.jme3.material.Material;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.pipeline.OpaquePipeline;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.*;
import com.jme3.scene.control.Control;
import com.jme3.util.clone.Cloner;
import com.jme3.util.clone.JmeCloneable;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * Groups compatible geometry for instanced drawing. GPU Scene can consume the
 * same source instances without changing their scene ownership or persistence.
 * Standard legacy batches keep one transform slot per source. Camera movement
 * does not repack matrices. Explicit custom predicates still run per view. All mutations
 * belong to the scene thread; GPU ownership is viewport-local and never saved.
 * <pre>{@code
 * // 第一步：使用普通材质和模型；为传统实例化路径开启材质声明。
 * material.setBoolean("UseInstancing", true);
 * InstancedNode plants = new InstancedNode("Plants");
 * rootNode.attachChild(plants);
 * plants.attachChild(firstPlant);
 * plants.attachChild(secondPlant);
 * plants.instance();
 * // 第二步：开启 GPU Scene；兼容组自动以源实例注册，无需解散节点。
 * renderManager.setGpuSceneEnabled(true);
 * // 第三步：关闭后自动恢复传统实例化。阴影视口不沿用主视图可见集。
 * renderManager.setGpuSceneEnabled(false);
 * // 第四步：增删实例后调用 instance()；变换继续使用普通 Spatial setter。
 * plants.attachChild(thirdPlant);
 * plants.instance();
 * // 第五步：在场景线程移动单个源对象，下一次准备只改动它的矩阵槽位。
 * firstPlant.move(1f, 0f, 0f);
 * }</pre>
 */
public class InstancedNode extends GeometryGroupNode {

    static int getGeometryStartIndex2(Geometry geom) {
        return getGeometryStartIndex(geom);
    }

    static void setGeometryStartIndex2(Geometry geom, int startIndex) {
        setGeometryStartIndex(geom, startIndex);
    }

    private static final class InstanceTypeKey implements Cloneable, JmeCloneable {

        Mesh mesh;
        Material material;
        int lodLevel;

        public InstanceTypeKey(Mesh mesh, Material material, int lodLevel) {
            this.mesh = mesh;
            this.material = material;
            this.lodLevel = lodLevel;
        }

        public InstanceTypeKey(){
        }

        @Override
        public int hashCode() {
            int hash = 3;
            hash = 41 * hash + this.mesh.hashCode();
            hash = 41 * hash + this.material.hashCode();
            hash = 41 * hash + this.lodLevel;
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            final InstanceTypeKey other = (InstanceTypeKey) obj;
            if (this.mesh != other.mesh) {
                return false;
            }
            if (this.material != other.material) {
                return false;
            }
            if (this.lodLevel != other.lodLevel) {
                return false;
            }
            return true;
        }

        @Override
        public InstanceTypeKey clone() {
            try {
                return (InstanceTypeKey) super.clone();
            } catch (CloneNotSupportedException ex) {
                throw new AssertionError();
            }
        }

        @Override
        public Object jmeClone() {
            try {
                return super.clone();
            } catch (CloneNotSupportedException e) {
                throw new AssertionError();
            }
        }

        @Override
        public void cloneFields(Cloner cloner, Object original) {
            this.mesh = cloner.clone(mesh);
            this.material = cloner.clone(material);
        }
    }

    private static class InstancedNodeControl implements Control, JmeCloneable {

        private InstancedNode node;

        public InstancedNodeControl() {
        }

        public InstancedNodeControl(InstancedNode node) {
            this.node = node;
        }

        @Deprecated
        @Override
        public Control cloneForSpatial(Spatial spatial) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object jmeClone() {
            try {
                return super.clone();
            } catch (CloneNotSupportedException e) {
                throw new RuntimeException("Error cloning control", e);
            }
        }

        @Override
        public void cloneFields (Cloner cloner, Object original) {
            this.node = cloner.clone(node);
        }

        @Override
        public void setSpatial(Spatial spatial) {
        }

        @Override
        public void update(float tpf){
        }

        @Override
        public void render(RenderManager rm, ViewPort vp) {
            node.renderFromControl(rm, vp);
        }

        @Override
        public void write(JmeExporter ex) throws IOException {
        }

        @Override
        public void read(JmeImporter im) throws IOException {
        }
    }

    InstanceLightmaps lightmaps;
    private transient Geometry detachingReceiver;
    private InstancedNodeControl control;

    protected HashMap<Geometry, InstancedGeometry> igByGeom
            = new HashMap<>();

    private InstanceTypeKey lookUp = new InstanceTypeKey();

    private HashMap<InstanceTypeKey, InstancedGeometry> instancesMap =
            new HashMap<>();

    /**
     * Serialization only. Do not use.
     */
    protected InstancedNode() {
        super();
        // NOTE: since we are deserializing,
        // the control is going to be added automatically here.
    }

    public InstancedNode(String name) {
        super(name);
        control = new InstancedNodeControl(this);
        addControl(control);
    }

    private void renderFromControl(RenderManager manager, ViewPort viewport) {
        OpaquePipeline pipeline = manager.getPipeline(viewport);
        for (InstancedGeometry ig : instancesMap.values()) {
            if (pipeline instanceof com.jme3.renderer.gpuscene.GpuScenePipeline && ig.usesStableSlots()
                    && ((com.jme3.renderer.gpuscene.GpuScenePipeline) pipeline).ownsInstanceGroup(ig)) {
                continue;
            }
            if (pipeline == null || !pipeline.handlesSceneQueue(ig)) {
                prepareInstances(ig, viewport.getCamera());
            }
        }
    }

    /**
     * Prepares a legacy packet for this viewport. Adopted GPU Scene packets skip
     * this hook even with processors. Actual legacy shadow draws ensure their
     * resident slots are current before binding. Scene-thread only.
     * @param group borrowed generated packet
     * @param camera current viewport camera
     */
    protected void prepareInstances(InstancedGeometry group, com.jme3.renderer.Camera camera) {
        group.updateInstances(camera);
    }

    /**
     * Returns the generated group containing a source geometry, or null. The
     * result is borrowed, may change after edits, and must not be attached,
     * detached or modified by the caller. Scene-thread only. GPU Scene uses this
     * lookup to invalidate a complete group when one source becomes incompatible;
     * application code continues to edit sources as in the class example.
     * @param source authored source geometry
     * @return current generated group, or null when not managed by this node
     */
    public InstancedGeometry getInstanceBatch(Geometry source) {
        return igByGeom.get(source);
    }

    /**
     * Switches the material of a complete instance batch on the scene thread.
     * Use this for temporary whole-batch bindings such as virtual textures.
     * Ordinary per-source edits still use Geometry.setMaterial and may regroup.
     * The switch keeps the packet, its instance buffers and its scene membership
     * intact. A detached packet or a conflicting target batch is left unchanged.
     * <pre>{@code
     * // 第一步：在场景线程找出源几何对应的批次，保留原材质。
     * InstancedGeometry batch = plants.getInstanceBatch(source);
     * Material original = batch.getMaterial();
     * // 第二步：整个批次共用同一个开启 UseInstancing 的预览材质。
     * if (plants.replaceInstanceMaterial(batch, preview)) {
     *     // 第三步：预览结束后，在编辑或保存前恢复原材质。
     *     plants.replaceInstanceMaterial(batch, original);
     * }
     * }</pre>
     * @param batch generated batch owned by this node
     * @param target compatible instanced material for all its sources
     * @return true if the requested binding is in effect
     */
    public boolean replaceInstanceMaterial(InstancedGeometry batch, Material target) {
        if (batch.getParent() != this || target == null
                || !Boolean.TRUE.equals(target.getParamValue("UseInstancing"))) {
            return false;
        }
        InstanceTypeKey previous = new InstanceTypeKey(batch.getMesh(), batch.getMaterial(), batch.getLodLevel());
        if (instancesMap.get(previous) != batch) {
            return false;
        }
        if (batch.getMaterial() == target) {
            return true;
        }
        InstanceTypeKey next = new InstanceTypeKey(batch.getMesh(), target, batch.getLodLevel());
        if (instancesMap.containsKey(next)) {
            return false;
        }
        // Publish the new key first. Each source setter will look up the same
        // packet instead of detaching the last source and freeing its buffers.
        instancesMap.remove(previous);
        instancesMap.put(next, batch);
        batch.setMaterial(target);
        for (Geometry source : batch.getGeometries()) {
            if (source != null) {
                source.setMaterial(target);
            }
        }
        return true;
    }

    /**
     * Whether this node has only its built-in instance-buffer render control.
     * GPU Scene may skip that control and the complete child traversal when all
     * descendants are independently submitted. Extra application controls always
     * prevent this optimization. This is a read-only scene-thread integration
     * query, not a switch; use the GPU Scene enable/disable API in the class
     * example to select the rendering path.
     * @return true if skipping render controls cannot suppress application callbacks
     */
    public boolean hasOnlyInstanceRenderControl() {
        return getNumControls() == 1 && getControl(0) == control;
    }

    private InstancedGeometry lookUpByGeometry(Geometry geom) {
        lookUp.mesh = geom.getMesh();
        lookUp.material = geom.getMaterial();
        lookUp.lodLevel = geom.getLodLevel();

        InstancedGeometry ig = instancesMap.get(lookUp);

        if (ig == null) {
            ig = new InstancedGeometry(
                    "mesh-" + System.identityHashCode(lookUp.mesh) + "," +
                    "material-" + lookUp.material.getMaterialDef().getName() + ","
                    + "lod-" + lookUp.lodLevel);
            ig.setMaterial(lookUp.material);
            ig.setMesh(lookUp.mesh);
            if (lookUp.lodLevel > 0) ig.setLodLevel(lookUp.lodLevel);
            ig.setUserData(UserData.JME_PHYSICSIGNORE, true);
            ig.setCullHint(CullHint.Never);
            ig.setShadowMode(RenderQueue.ShadowMode.Inherit);
            instancesMap.put(lookUp.clone(), ig);
            attachChild(ig);
        }

        return ig;
    }

    private void addToInstancedGeometry(Geometry geom) {
        // A duplicate must not inherit the source tile, even with shared materials.
        if (lightmaps != null && lightmaps.find(geom) == null) {
            for (InstanceLightmaps.Page page : lightmaps.pages) {
                if (geom.getMaterial() == page.material
                        || geom.getMaterial().getParamValue("GiStaticLightmap") == page.atlas) {
                    geom.setMaterial(page.original);
                    geom.setMesh(page.source);
                    break;
                }
            }
        }
        Material material = geom.getMaterial();
        MatParam param = material.getParam("UseInstancing");
        if (param == null || !((Boolean)param.getValue()).booleanValue()) {
            throw new IllegalStateException("You must set the 'UseInstancing' "
                    + "parameter to true on the material prior "
                    + "to adding it to InstancedNode");
        }

        InstancedGeometry ig = lookUpByGeometry(geom);
        igByGeom.put(geom, ig);
        geom.associateWithGroupNode(this, 0);
        ig.addInstance(geom);
    }

    private void removeFromInstancedGeometry(Geometry geom) {
        InstancedGeometry ig = igByGeom.remove(geom);
        if (ig != null) {
            ig.deleteInstance(geom);
            if (ig.isEmpty()) {
                detachChild(ig);
            }
        }
    }

    private void relocateInInstancedGeometry(Geometry geom) {
        if (geom == detachingReceiver) {
            return;
        }
        InstancedGeometry oldIG = igByGeom.get(geom);
        InstancedGeometry newIG = lookUpByGeometry(geom);
        if (oldIG != newIG) {
            if (oldIG == null) {
                throw new AssertionError();
            }
            oldIG.deleteInstance(geom);
            if (oldIG.isEmpty()) {
                detachChild(oldIG);
            }
            newIG.addInstance(geom);
            igByGeom.put(geom, newIG);
            if (lightmaps != null && lightmaps.isEnabled()) {
                InstanceLightmaps.Page page = lightmaps.find(geom);
                if (page != null && newIG.getMaterial() == page.material) {
                    newIG.setLightmapPage(page);
                }
            }
        }
    }

    private void ungroupSceneGraph(Spatial s) {
        if (s instanceof Node) {
            for (Spatial sp : ((Node) s).getChildren()) {
                ungroupSceneGraph(sp);
            }
        } else if (s instanceof Geometry) {
            Geometry g = (Geometry) s;
            if (g.isGrouped()) {
                // Will invoke onGeometryUnassociated automatically.
                g.unassociateFromGroupNode();

                if (InstancedNode.getGeometryStartIndex(g) != -1) {
                    throw new AssertionError();
                }
            }
        }
    }

    @Override
    public Spatial detachChildAt(int index) {
        Spatial s = super.detachChildAt(index);
        if (s instanceof Node) {
            ungroupSceneGraph(s);
        } else if (s instanceof InstancedGeometry) {
            InstancedGeometry ig = (InstancedGeometry) s;
            lookUp.mesh = ig.getMesh();
            lookUp.material = ig.getMaterial();
            lookUp.lodLevel = ig.getLodLevel();

            instancesMap.remove(lookUp, ig);
            ig.cleanup();
        }
        return s;
    }

    private void instanceSubtree(Spatial n) {
        if (n instanceof Geometry) {
            Geometry g = (Geometry) n;
            if (!g.isGrouped() && g.getBatchHint() != BatchHint.Never) {
                addToInstancedGeometry(g);
            }
        } else if (n instanceof Node) {
            for (Spatial child : ((Node) n).getChildren()) {
                if (child instanceof GeometryGroupNode) {
                    continue;
                }
                instanceSubtree(child);
            }
        }
    }

    public void instance() {
        instanceSubtree(this);
    }

    /**
     * Groups only a newly added subtree, retaining existing packets. This avoids
     * walking the full collection for each vegetation brush dab. The subtree must
     * already belong to this node; nested GeometryGroupNodes remain independent.
     * Use on the scene thread after attaching and enabling UseInstancing on its
     * materials, as in the class example: {@code plants.instance(thirdPlant);}.
     * @param subtree authored child/subtree (not null)
     */
    public void instance(Spatial subtree) {
        Spatial owner = subtree;
        while (owner != null && owner != this) {
            owner = owner.getParent();
        }
        if (owner != this || subtree instanceof InstancedGeometry) {
            throw new IllegalArgumentException("The subtree must belong to this instance node");
        }
        instanceSubtree(subtree);
    }

    @Override
    public InstancedNode clone() {
        return clone(true);
    }

    @Override
    public InstancedNode clone(boolean cloneMaterials) {
        // cloneFields remaps the controls, sources, packets and lookup tables as
        // one graph. Rebuilding here would discard those valid associations.
        return (InstancedNode) super.clone(cloneMaterials);
    }

    /**
     *  Called internally by com.jme3.util.clone.Cloner.  Do not call directly.
     */
    @Override
    public void cloneFields(Cloner cloner, Object original) {
        super.cloneFields(cloner, original);

        this.control = cloner.clone(control);
        this.lookUp = cloner.clone(lookUp);

        HashMap<Geometry, InstancedGeometry> newIgByGeom = new HashMap<>();
        for (Map.Entry<Geometry, InstancedGeometry> e : igByGeom.entrySet()) {
            newIgByGeom.put(cloner.clone(e.getKey()), cloner.clone(e.getValue()));
        }
        this.igByGeom = newIgByGeom;

        HashMap<InstanceTypeKey, InstancedGeometry> newInstancesMap = new HashMap<>();
        for (Map.Entry<InstanceTypeKey, InstancedGeometry> e : instancesMap.entrySet()) {
            newInstancesMap.put(cloner.clone(e.getKey()), cloner.clone(e.getValue()));
        }
        this.instancesMap = newInstancesMap;
        if (lightmaps != null) {
            lightmaps = cloner.clone(lightmaps);
            lightmaps.reconnect(this);
        }
    }

    @Override
    public void onTransformChange(Geometry geom) {
        InstancedGeometry batch = igByGeom.get(geom);
        if (batch != null) {
            batch.markTransformDirty(geom);
        }
    }

    @Override
    public void onBoundChange(Geometry geom) {
        InstancedGeometry ig = igByGeom.get(geom);
        if (ig != null) {
            // Keep the group's bound lazy and coalesce changes to its sources.
            ig.forceRefresh(false, true, false);
        }
    }

    @Override
    public void onMaterialChange(Geometry geom) {
        relocateInInstancedGeometry(geom);
    }

    @Override
    public void onMeshChange(Geometry geom) {
        relocateInInstancedGeometry(geom);
    }

    @Override
    public void onGeometryUnassociated(Geometry geom) {
        removeFromInstancedGeometry(geom);
        InstanceLightmaps.Page page = lightmaps == null ? null : lightmaps.find(geom);
        if (page != null) {
            // The group link is cleared by Geometry after this callback. Do not
            // re-register the leaving object when restoring its authored inputs.
            detachingReceiver = geom;
            try {
                lightmaps = lightmaps.detach(geom);
                geom.setMaterial(page.original);
                if (geom.getMesh() != page.source) {
                    geom.setMesh(page.source);
                }
                if (lightmaps != null) {
                    lightmaps.reconnect(this);
                }
            } finally {
                detachingReceiver = null;
            }
        }
    }

    @Override
    public void write(JmeExporter ex) throws IOException {
        super.write(ex);
        ex.getCapsule(this).write(control, "control", null);
        ex.getCapsule(this).write(lightmaps, "instanceLightmaps", null);
    }

    @Override
    public void read(JmeImporter im) throws IOException {
        super.read(im);
        control = (InstancedNodeControl) im.getCapsule(this).readSavable("control", null);
        if (control == null) {
            control = new InstancedNodeControl(this);
            addControl(control);
        } else {
            control.node = this;
        }
        // Group associations, lookup maps and visible counts are runtime state.
        // Rebuild from authored children after Node has restored the hierarchy.
        for (int i = children.size() - 1; i >= 0; i--) {
            if (children.get(i) instanceof InstancedGeometry) {
                detachChildAt(i);
            }
        }
        instance();
        lightmaps = (InstanceLightmaps) im.getCapsule(this).readSavable("instanceLightmaps", null);
        if (lightmaps != null) {
            lightmaps.reconnect(this);
        }
    }
}
