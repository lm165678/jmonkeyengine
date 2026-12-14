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
package com.jme3.scene;

import com.jme3.anim.AnimComposer;
import com.jme3.anim.CharacterRig;
import com.jme3.anim.graph.AnimationGraph;
import com.jme3.asset.AssetManager;
import com.jme3.asset.ModelKey;
import com.jme3.export.InputCapsule;
import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.export.OutputCapsule;
import com.jme3.export.Savable;
import com.jme3.environment.gi.ProbeLightmapControl;
import com.jme3.util.SafeArrayList;
import com.jme3.util.clone.Cloner;

import java.io.IOException;
import java.util.*;
import java.util.Map.Entry;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The AssetLinkNode does not store its children when exported to file.
 * Instead, you can add a list of AssetKeys that will be loaded and attached
 * when the AssetLinkNode is restored.
 * Scene-owned Lightmap bindings are an exception: their UV mesh and control are
 * stored as per-instance overrides and restored after loading the linked model.
 * The source model and its materials are never written by this operation.
 * A changed source hierarchy or mesh invalidates its matching override rather
 * than applying a bake to different geometry. Older files have no overrides.
 * A rig edited on a linked instance also saves its definition and driving
 * graph with this link. Unedited instances keep inheriting the source rig.
 * Runtime bindings and solved poses are never included in this override.
 * Capture, save and reload on the owning scene thread, outside rendering.
 * <pre>{@code
 * // 第一步：两个场景分别链接同一个源模型，模型文件保持共享。
 * AssetLinkNode linked = new AssetLinkNode(new ModelKey("Models/Room.j3o"));
 * linked.attachLinkedChildren(assetManager);
 * scene.attachChild(linked);
 * // 第二步：在各场景烘焙，为接收几何体设置 UV2 和 ProbeLightmapControl。
 * // 第三步：分别保存场景 J3O；重载会恢复该场景自己的网格与 Lightmap 引用。
 * // 原模型更新后，如层级或网格不匹配，需要在对应场景重新烘焙。
 * // 第四步（角色）：在场景里选链接角色，打开 Rig / IK 修改并保存场景。
 * // 第五步：重新加载场景，自动恢复该实例的约束。删除全部约束后保存可停用。
 * rootNode.attachChild(assetManager.loadModel("Scenes/Actors.j3o"));
 * }</pre>
 *
 * @author normenhansen
 */
public class AssetLinkNode extends Node {

    protected ArrayList<ModelKey> assetLoaderKeys = new ArrayList<>();
    protected Map<ModelKey, Spatial> assetChildren = new HashMap<>();
    private ArrayList<LinkedLightmap> lightmapOverrides = new ArrayList<>();
    private ArrayList<LinkedRig> rigOverrides = new ArrayList<>();
    private transient Map<Geometry, Mesh> linkedBaseMeshes = new IdentityHashMap<>();

    public AssetLinkNode() {
    }

    public AssetLinkNode(ModelKey key) {
        this(key.getName(), key);
    }

    public AssetLinkNode(String name, ModelKey key) {
        super(name);
        assetLoaderKeys.add(key);
    }

    /**
     *  Called internally by com.jme3.util.clone.Cloner.  Do not call directly.
     */
    @Override
    public void cloneFields(Cloner cloner, Object original) {
        super.cloneFields(cloner, original);

        // This is a change in behavior because the old version did not clone
        // this list... changes to one clone would be reflected in all.
        // I think that's probably undesirable. -pspeed
        this.assetLoaderKeys = cloner.clone(assetLoaderKeys);
        this.assetChildren = new HashMap<ModelKey, Spatial>();
        AssetLinkNode source = (AssetLinkNode) original;
        for (Map.Entry<ModelKey, Spatial> entry : source.assetChildren.entrySet()) {
            assetChildren.put(cloner.clone(entry.getKey()), cloner.clone(entry.getValue()));
        }
        lightmapOverrides = cloner.clone(source.lightmapOverrides);
        // Snapshots are read-only. setRig copies the definition for each owner.
        rigOverrides = new ArrayList<>(source.rigOverrides);
        linkedBaseMeshes = new IdentityHashMap<>();
        for (Map.Entry<Geometry, Mesh> entry : source.linkedBaseMeshes.entrySet()) {
            linkedBaseMeshes.put(cloner.clone(entry.getKey()), cloner.clone(entry.getValue()));
        }
    }

    /**
     * Add a "linked" child. These are loaded from the assetManager when the
     * AssetLinkNode is loaded from a binary file.
     *
     * @param key the ModelKey to add
     */
    public void addLinkedChild(ModelKey key) {
        if (assetLoaderKeys.contains(key)) {
            return;
        }
        assetLoaderKeys.add(key);
    }

    public void removeLinkedChild(ModelKey key) {
        assetLoaderKeys.remove(key);
    }

    public ArrayList<ModelKey> getAssetLoaderKeys() {
        return assetLoaderKeys;
    }

    public void attachLinkedChild(AssetManager manager, ModelKey key) {
        addLinkedChild(key);
        Spatial child = manager.loadAsset(key);
        assetChildren.put(key, child);
        rememberBaseMeshes(child);
        attachChild(child);
    }

    public void attachLinkedChild(Spatial spat, ModelKey key) {
        addLinkedChild(key);
        assetChildren.put(key, spat);
        rememberBaseMeshes(spat);
        attachChild(spat);
    }

    public void detachLinkedChild(ModelKey key) {
        Spatial spatial = assetChildren.get(key);
        if (spatial != null) {
            detachChild(spatial);
        }
        removeLinkedChild(key);
        assetChildren.remove(key);
    }

    public void detachLinkedChild(Spatial child, ModelKey key) {
        removeLinkedChild(key);
        assetChildren.remove(key);
        detachChild(child);
    }

    /**
     * Loads the linked children AssetKeys from the AssetManager and attaches them to the Node<br>
     * If they are already attached, they will be reloaded.
     *
     * @param manager for loading assets
     */
    public void attachLinkedChildren(AssetManager manager) {
        detachLinkedChildren();
        for (Iterator<ModelKey> it = assetLoaderKeys.iterator(); it.hasNext();) {
            ModelKey assetKey = it.next();
            Spatial curChild = assetChildren.get(assetKey);
            if (curChild != null) {
                curChild.removeFromParent();
            }
            Spatial child = manager.loadAsset(assetKey);
            attachChild(child);
            assetChildren.put(assetKey, child);
            rememberBaseMeshes(child);
        }
        applyLightmapOverrides();
        applyRigOverrides();
    }

    public void detachLinkedChildren() {
        linkedBaseMeshes.clear();
        Set<Entry<ModelKey, Spatial>> set = assetChildren.entrySet();
        for (Iterator<Entry<ModelKey, Spatial>> it = set.iterator(); it.hasNext();) {
            Entry<ModelKey, Spatial> entry = it.next();
            entry.getValue().removeFromParent();
            it.remove();
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public void read(JmeImporter importer) throws IOException {
        super.read(importer);

        final InputCapsule capsule = importer.getCapsule(this);
        final AssetManager assetManager = importer.getAssetManager();

        assetLoaderKeys = capsule.readSavableArrayList("assetLoaderKeyList", new ArrayList<>());
        lightmapOverrides = capsule.readSavableArrayList("linkedLightmaps", new ArrayList<>());
        rigOverrides = capsule.readSavableArrayList("linkedRigs", new ArrayList<>());
        linkedBaseMeshes = new IdentityHashMap<>();

        for (final Iterator<ModelKey> iterator = assetLoaderKeys.iterator(); iterator.hasNext(); ) {

            final ModelKey modelKey = iterator.next();
            final Spatial child = assetManager.loadAsset(modelKey);

            if (child != null) {
                child.parent = this;
                children.add(child);
                assetChildren.put(modelKey, child);
                rememberBaseMeshes(child);
            } else {
                Logger.getLogger(this.getClass().getName()).log(Level.WARNING,
                        "Cannot locate {0} for asset link node {1}", new Object[]{modelKey, key});
            }
        }
        applyLightmapOverrides();
        applyRigOverrides();
    }

    @Override
    public void write(JmeExporter e) throws IOException {
        lightmapOverrides = snapshotLightmaps();
        rigOverrides = snapshotRigs();
        SafeArrayList<Spatial> childList = children;
        children = new SafeArrayList<>(Spatial.class);
        try {
            super.write(e);
            OutputCapsule capsule = e.getCapsule(this);
            capsule.writeSavableArrayList(assetLoaderKeys, "assetLoaderKeyList", null);
            capsule.writeSavableArrayList(lightmapOverrides.isEmpty() ? null : lightmapOverrides,
                    "linkedLightmaps", null);
            capsule.writeSavableArrayList(rigOverrides.isEmpty() ? null : rigOverrides, "linkedRigs", null);
        } finally {
            children = childList;
        }
    }

    private ArrayList<LinkedRig> snapshotRigs() {
        ArrayList<LinkedRig> result = new ArrayList<>();
        for (ModelKey key : assetLoaderKeys) {
            Spatial root = assetChildren.get(key);
            if (root == null) {
                for (LinkedRig saved : rigOverrides) {
                    if (key.equals(saved.key)) {
                        result.add(saved);
                    }
                }
                continue;
            }
            root.depthFirstTraversal(owner -> {
                AnimComposer composer = owner.getControl(AnimComposer.class);
                if (composer != null && composer.getRigRevision() != 0) {
                    LinkedRig saved = new LinkedRig();
                    saved.key = key;
                    saved.path = CharacterRig.path(root, owner);
                    saved.rig = composer.getRig();
                    saved.graph = owner.getUserData(AnimationGraph.USER_DATA);
                    result.add(saved);
                }
            });
        }
        return result;
    }

    private void applyRigOverrides() {
        for (LinkedRig saved : rigOverrides) {
            Spatial root = assetChildren.get(saved.key);
            Spatial owner = root == null ? null : CharacterRig.resolve(root, saved.path);
            if (owner == null || AnimationGraph.nodePath(root, owner) == null
                    || !saved.path.equals(CharacterRig.path(root, owner))) {
                Logger.getLogger(getClass().getName()).warning("Cannot rebind linked rig " + saved.path);
                continue;
            }
            AnimComposer composer = owner.getControl(AnimComposer.class);
            if (composer == null) {
                if (saved.rig == null || saved.rig.constraints.isEmpty()) {
                    continue;
                }
                Spatial skin = CharacterRig.resolve(owner, saved.rig.constraints.get(0).skin);
                if (skin == null || skin.getControl(com.jme3.anim.SkinningControl.class) == null) {
                    continue;
                }
                composer = new AnimComposer();
                owner.addControl(composer);
            }
            composer.setRig(saved.rig);
            owner.setUserData(AnimationGraph.USER_DATA, saved.graph);
        }
    }

    /** Definition only. A null rig explicitly clears the source rig for this instance. */
    public static final class LinkedRig implements Savable {
        private ModelKey key;
        private String path;
        private CharacterRig rig;
        private String graph;

        @Override
        public void write(JmeExporter exporter) throws IOException {
            OutputCapsule capsule = exporter.getCapsule(this);
            capsule.write(key, "key", null);
            capsule.write(path, "path", ".");
            capsule.write(rig, "rig", null);
            capsule.write(graph, "graph", null);
        }

        @Override
        public void read(JmeImporter importer) throws IOException {
            InputCapsule capsule = importer.getCapsule(this);
            key = (ModelKey) capsule.readSavable("key", null);
            path = capsule.readString("path", ".");
            rig = (CharacterRig) capsule.readSavable("rig", null);
            graph = capsule.readString("graph", null);
        }
    }

    private void rememberBaseMeshes(Spatial root) {
        root.depthFirstTraversal(spatial -> {
            if (spatial instanceof Geometry) {
                Geometry geometry = (Geometry) spatial;
                linkedBaseMeshes.put(geometry, geometry.getMesh());
            }
        });
    }

    private ArrayList<LinkedLightmap> snapshotLightmaps() {
        ArrayList<LinkedLightmap> result = new ArrayList<>();
        for (ModelKey key : assetLoaderKeys) {
            Spatial root = assetChildren.get(key);
            if (root != null) {
                collectLightmaps(key, root, new int[0], new String[]{root.getName()}, result);
            }
        }
        return result;
    }

    private void collectLightmaps(ModelKey key, Spatial spatial, int[] path, String[] names,
            ArrayList<LinkedLightmap> result) {
        if (spatial instanceof Geometry) {
            Geometry geometry = (Geometry) spatial;
            ProbeLightmapControl control = geometry.getControl(ProbeLightmapControl.class);
            boolean previous = false;
            for (LinkedLightmap saved : lightmapOverrides) {
                if (key.equals(saved.key) && Arrays.equals(path, saved.path)) {
                    previous = true;
                    break;
                }
            }
            Mesh source = linkedBaseMeshes.get(geometry);
            boolean changedUv = source != geometry.getMesh() && geometry.getMesh() != null
                    && geometry.getMesh().getBuffer(VertexBuffer.Type.TexCoord2) != null;
            if ((control != null || previous || changedUv) && !isDeformable(geometry)) {
                if (source != null) {
                    result.add(new LinkedLightmap(key, path, names, meshSignature(source),
                            geometry, geometry.getMesh(), control));
                }
            }
        } else if (spatial instanceof Node) {
            List<Spatial> nested = ((Node) spatial).getChildren();
            for (int index = 0; index < nested.size(); index++) {
                int[] childPath = Arrays.copyOf(path, path.length + 1);
                childPath[path.length] = index;
                String[] childNames = Arrays.copyOf(names, names.length + 1);
                childNames[names.length] = nested.get(index).getName();
                collectLightmaps(key, nested.get(index), childPath, childNames, result);
            }
        }
    }

    private void applyLightmapOverrides() {
        for (LinkedLightmap saved : lightmapOverrides) {
            Spatial current = assetChildren.get(saved.key);
            boolean valid = current != null && saved.names != null && saved.path != null
                    && saved.names.length == saved.path.length + 1
                    && Objects.equals(current.getName(), saved.names[0]);
            if (valid) {
                for (int index = 0; index < saved.path.length; index++) {
                    if (!(current instanceof Node) || saved.path[index] < 0
                            || saved.path[index] >= ((Node) current).getQuantity()) {
                        valid = false;
                        break;
                    }
                    current = ((Node) current).getChild(saved.path[index]);
                    if (!Objects.equals(current.getName(), saved.names[index + 1])) {
                        valid = false;
                        break;
                    }
                }
            }
            if (!valid || !(current instanceof Geometry) || saved.mesh == null
                    || isDeformable((Geometry) current)
                    || meshSignature(linkedBaseMeshes.get((Geometry) current)) != saved.signature) {
                Logger.getLogger(AssetLinkNode.class.getName()).log(Level.WARNING,
                        "Linked Lightmap skipped after source model changed: {0}", saved.key);
                continue;
            }
            Geometry geometry = (Geometry) current;
            if (saved.receiver != null && saved.receiver.getClass() == geometry.getClass()) {
                // Shadow snapshots can reference this exact serialized receiver.
                // Adopt it while retaining the freshly linked material and placement.
                Geometry restored = saved.receiver;
                restored.setMaterial(geometry.getMaterial());
                restored.setLocalTransform(geometry.getLocalTransform());
                Mesh base = linkedBaseMeshes.remove(geometry);
                linkedBaseMeshes.put(restored, base);
                if (geometry.getParent() != null) {
                    Node parent = geometry.getParent();
                    int index = parent.getChildIndex(geometry);
                    parent.detachChild(geometry);
                    parent.attachChildAt(restored, index);
                } else {
                    assetChildren.put(saved.key, restored);
                }
                // A linked root Geometry is also an immediate child of this node.
                if (assetChildren.get(saved.key) == geometry) {
                    assetChildren.put(saved.key, restored);
                }
                geometry = restored;
            }
            geometry.removeControl(ProbeLightmapControl.class);
            geometry.setMesh(saved.mesh);
            if (saved.control != null) {
                geometry.addControl(saved.control);
            }
        }
    }

    private static long meshSignature(Mesh mesh) {
        if (mesh == null) {
            return 0;
        }
        long hash = 0xcbf29ce484222325L;
        hash = (hash ^ mesh.getMode().ordinal()) * 0x100000001b3L;
        for (VertexBuffer.Type type : new VertexBuffer.Type[]{VertexBuffer.Type.Position,
                VertexBuffer.Type.Normal, VertexBuffer.Type.TexCoord, VertexBuffer.Type.Index}) {
            VertexBuffer buffer = mesh.getBuffer(type);
            hash = (hash ^ type.ordinal()) * 0x100000001b3L;
            if (buffer == null) {
                continue;
            }
            java.nio.Buffer values = buffer.getData();
            hash = (hash ^ buffer.getNumComponents()) * 0x100000001b3L;
            hash = (hash ^ values.limit()) * 0x100000001b3L;
            for (int index = 0; index < values.limit(); index++) {
                int value;
                if (values instanceof java.nio.FloatBuffer) {
                    value = Float.floatToIntBits(((java.nio.FloatBuffer) values).get(index));
                } else if (values instanceof java.nio.IntBuffer) {
                    value = ((java.nio.IntBuffer) values).get(index);
                } else if (values instanceof java.nio.ShortBuffer) {
                    value = ((java.nio.ShortBuffer) values).get(index) & 0xffff;
                } else if (values instanceof java.nio.ByteBuffer) {
                    value = ((java.nio.ByteBuffer) values).get(index) & 0xff;
                } else {
                    return 0;
                }
                hash = (hash ^ value) * 0x100000001b3L;
            }
        }
        return hash;
    }

    private static boolean isDeformable(Geometry geometry) {
        if (geometry.getMesh() == null || geometry.getMesh().isAnimated() || geometry.getMesh().hasMorphTargets()) {
            return true;
        }
        for (Spatial owner = geometry; owner != null; owner = owner.getParent()) {
            if (owner.getControl(com.jme3.anim.SkinningControl.class) != null
                    || owner.getControl(com.jme3.animation.SkeletonControl.class) != null
                    || owner.getControl(com.jme3.anim.MorphControl.class) != null) {
                return true;
            }
        }
        return false;
    }

    /** Serialized scene-local state, instantiated by the binary importer. */
    public static final class LinkedLightmap implements Savable, com.jme3.util.clone.JmeCloneable, Cloneable {
        private ModelKey key;
        private int[] path;
        private String[] names;
        private long signature;
        private Geometry receiver;
        private Mesh mesh;
        private ProbeLightmapControl control;

        public LinkedLightmap() {
        }

        private LinkedLightmap(ModelKey key, int[] path, String[] names, long signature,
                Geometry receiver, Mesh mesh, ProbeLightmapControl control) {
            this.key = key;
            this.path = path;
            this.names = names;
            this.signature = signature;
            this.receiver = receiver;
            this.mesh = mesh;
            this.control = control;
        }

        @Override
        public Object jmeClone() {
            try {
                return super.clone();
            } catch (CloneNotSupportedException impossible) {
                throw new AssertionError(impossible);
            }
        }

        @Override
        public void cloneFields(Cloner cloner, Object original) {
            key = cloner.clone(key);
            path = cloner.clone(path);
            names = names == null ? null : names.clone();
            receiver = cloner.clone(receiver);
            mesh = cloner.clone(mesh);
            control = cloner.clone(control);
        }

        @Override
        public void write(JmeExporter exporter) throws IOException {
            OutputCapsule capsule = exporter.getCapsule(this);
            capsule.write(key, "key", null);
            capsule.write(path, "path", null);
            capsule.write(names, "names", null);
            capsule.write(signature, "signature", 0);
            capsule.write(receiver, "receiver", null);
            capsule.write(mesh, "mesh", null);
            capsule.write(control, "lightmap", null);
        }

        @Override
        public void read(JmeImporter importer) throws IOException {
            InputCapsule capsule = importer.getCapsule(this);
            key = (ModelKey) capsule.readSavable("key", null);
            path = capsule.readIntArray("path", null);
            names = capsule.readStringArray("names", null);
            signature = capsule.readLong("signature", 0);
            receiver = (Geometry) capsule.readSavable("receiver", null);
            mesh = (Mesh) capsule.readSavable("mesh", null);
            control = (ProbeLightmapControl) capsule.readSavable("lightmap", null);
        }
    }
}
