package com.jme3.commonmats.fur;

import com.jme3.anim.SkinningControl;
import com.jme3.bounding.BoundingBox;
import com.jme3.bounding.BoundingSphere;
import com.jme3.bounding.BoundingVolume;
import com.jme3.export.InputCapsule;
import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.export.OutputCapsule;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Spatial;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.scene.control.AbstractControl;
import com.jme3.util.BufferUtils;
import com.jme3.util.clone.Cloner;
import java.io.IOException;
import java.nio.FloatBuffer;

/**
 * Adds opaque, alpha-tested fur to one rigid or skinned triangle geometry. Requires
 * GLSL 330, hardware instancing, normals, UVs and a free TexCoord8. The base
 * and shells share one instance stream. Optional fins use a transient draw.
 * Mesh buffers are borrowed. Replace the mesh instead of editing it in place.
 * Use one control per geometry, on the application thread between frames.
 * <pre>{@code
 * // 第一步：选中角色的蒙皮 Geometry，保留父节点上的 AnimComposer 和 SkinningControl。
 * Material original = geometry.getMaterial();
 * Material fur = new Material(assetManager, FurControl.DEFINITION);
 * fur.setFloat("FurLength", 0.08f);
 * fur.setFloat("FurDensity", 160f);
 * fur.setFloat("FurThickness", 0.35f);
 * geometry.setMaterial(fur);
 * // 第二步：添加控制器。无需逐层调用渲染器。默认有 24 层和边缘鳍片。
 * FurControl control = new FurControl(32);
 * geometry.addControl(control);
 * // 第三步：可选，单相机下距离 8、16、32 个世界单位依次降低层数。
 * control.setLodDistance(8f);
 * // 第四步：静态模型保留 UV2 和原有 ProbeLightmapControl，按需切换到动态探针。
 * geometry.setMobility(com.jme3.scene.Mobility.Static);
 * // 场景已挂载烘焙好的 GiProbeVolume 时，切为 Dynamic 后由场景服务接管。
 * geometry.setMobility(com.jme3.scene.Mobility.Dynamic);
 * // 第五步：停用时恢复原网格。彻底移除效果时也恢复原材质。
 * geometry.removeControl(control);
 * geometry.setMaterial(original);
 * }</pre>
 * Static receivers use the resident lightmap on TexCoord2. Bake the source
 * surface before enabling shells. A missing lightmap never selects a baked
 * volume for a static draw. Dynamic receivers can use GiProbeVolume.
 * RayFlux follows the viewport's PBR lighting policy. With no field, the
 * normal PBR fallback applies. The base surface represents the coat in
 * surface capture and voxelization. Fins are for the color view and require
 * separate per-vertex buffers. FurDirection is an object-space bend, by
 * default (0, -0.25, 0). FurRootAO defaults to 0.45. FurNoise is optional,
 * sampled in linear space with repeat wrapping (R length, G brightness).
 * For skinned models keep the existing SkinningControl on this geometry
 * or an ancestor, after animation controls and before FurControl. Both
 * hardware and software skinning use the original four-weight bind pose.
 * Morph targets and object instancing cannot be combined with this coat.
 */
public final class FurControl extends AbstractControl {
    /** Asset key for use with the Material constructor. */
    public static final String DEFINITION = "Common/MatDefs/Fur/FurPBRLighting.j3md";
    private static final int DEFAULT_LAYERS = 24;
    private int layers = DEFAULT_LAYERS;
    private boolean finsEnabled = true;
    private float lodDistance;
    private Mesh source;
    private Mesh shells;
    private transient FurFins fins;
    private transient FurSkinBounds skinBounds;
    private transient int lod;
    private transient float padding = -1f;

    /** Creates the default 24-layer coat with distance LOD disabled. */
    public FurControl() {
    }

    /** @param layers number of shells excluding the support surface, 1 to 128 */
    public FurControl(int layers) {
        setLayers(layers);
    }

    /** @return the requested number of shells at full detail */
    public int getLayers() {
        return layers;
    }

    /** @param count full-detail shell count, 1 to 128, applied on the next logical update */
    public void setLayers(int count) {
        if (count < 1 || count > 128) {
            throw new IllegalArgumentException("Fur layers must be in [1, 128]");
        }
        layers = count;
    }

    /** @return whether edge strips are requested at close range */
    public boolean isFinsEnabled() {
        return finsEnabled;
    }

    /** @param enabled false to omit the additional edge mesh, useful on dense models */
    public void setFinsEnabled(boolean enabled) {
        finsEnabled = enabled;
        if (!enabled) {
            fins = null;
        }
    }

    /** @return first LOD distance in world units, zero disables LOD */
    public float getLodDistance() {
        return lodDistance;
    }

    /**
     * The last rendering camera selects the next update's LOD. Leave this
     * disabled for multiple independent views. Fins use only the nearest LOD.
     * @param distance first distance in world units, zero to restore full detail
     */
    public void setLodDistance(float distance) {
        if (!Float.isFinite(distance) || distance < 0f) {
            throw new IllegalArgumentException("Invalid fur LOD distance");
        }
        lodDistance = distance;
        lod = 0;
    }

    @Override
    public void setSpatial(Spatial target) {
        if (target != null && !(target instanceof Geometry)) {
            throw new IllegalArgumentException("Attach FurControl to a Geometry");
        }
        if (target == null) {
            restore();
        }
        super.setSpatial(target);
    }

    @Override
    public void setEnabled(boolean enabled) {
        if (!enabled) {
            restore();
        }
        super.setEnabled(enabled);
    }

    private void reconcileClone() {
        if (shells == null || spatial == null || !shells.isAnimated()) {
            return;
        }
        Mesh current = ((Geometry) spatial).getMesh();
        // Geometry.cloneFields calls cloneForAnim *after* cloning controls.
        // Recover the clone's private pose buffers even when disabled before its first update.
        if (current != null && current != shells
                && current.getBuffer(Type.TexCoord8) == shells.getBuffer(Type.TexCoord8)
                && current.getBuffer(Type.BindPosePosition) == shells.getBuffer(Type.BindPosePosition)) {
            shells = current;
            Mesh unlayered = current.clone();
            unlayered.clearBuffer(Type.TexCoord8);
            unlayered.setBound(source.getBound().clone());
            source = unlayered;
        }
    }

    private void retainHardwareBuffers() {
        if (shells != null && shells.isAnimated()) {
            // SkinningControl can create these lazily on the currently displayed mesh.
            retainBuffer(Type.HWBoneIndex);
            retainBuffer(Type.HWBoneWeight);
        }
    }

    private void retainBuffer(Type type) {
        VertexBuffer buffer = shells.getBuffer(type);
        if (buffer != null && buffer.getData() != null && source.getBuffer(type) != buffer) {
            source.clearBuffer(type);
            source.setBuffer(buffer);
        }
    }

    private void restore() {
        reconcileClone();
        if (shells != null && spatial != null && ((Geometry) spatial).getMesh() == shells) {
            retainHardwareBuffers();
            ((Geometry) spatial).setMesh(source);
        }
        shells = null;
        source = null;
        fins = null;
        skinBounds = null;
        padding = -1f;
        lod = 0;
    }

    private static Mesh shellMesh(Mesh base, int count) {
        Mesh result = base.clone();
        FloatBuffer data = BufferUtils.createFloatBuffer((count + 1) * 2);
        for (int i = 0; i <= count; i++) {
            data.put((float) i / count).put(-1f);
        }
        data.flip();
        VertexBuffer heights = new VertexBuffer(Type.TexCoord8);
        heights.setupData(VertexBuffer.Usage.Static, 2, VertexBuffer.Format.Float, data);
        heights.setInstanced(true);
        result.setBuffer(heights);
        return result;
    }

    @Override
    protected void controlUpdate(float tpf) {
        Geometry owner = (Geometry) spatial;
        reconcileClone();
        Material material = owner.getMaterial();
        if (material == null || !DEFINITION.equals(material.getMaterialDef().getAssetName())) {
            restore();
            return;
        }
        if (shells == null || owner.getMesh() != shells) {
            restore();
            Mesh mesh = owner.getMesh();
            if (mesh == null || mesh.getMode() != Mesh.Mode.Triangles || mesh.getBuffer(Type.Normal) == null
                    || mesh.getBuffer(Type.TexCoord) == null || mesh.getBuffer(Type.TexCoord8) != null
                    || mesh.getInstanceCount() != 1 || owner.isGrouped()
                    || mesh.hasMorphTargets()) {
                throw new IllegalArgumentException("Fur needs non-instanced triangles with normals, UVs, free TexCoord8 and no morph targets");
            }
            if (mesh.isAnimated()) {
                FurSkinBounds.validate(mesh);
            }
            source = mesh;
        }
        int count = Math.max(1, layers >> lod);
        if (shells == null || shells.getInstanceCount() != count + 1) {
            retainHardwareBuffers();
            shells = shellMesh(source, count);
            owner.setMesh(shells);
            padding = -1f;
        }
        float length = (Float) material.getParamValue("FurLength");
        Vector3f bend = material.getParamValue("FurDirection");
        float margin = Math.max(0f, length) * (1f + bend.length());
        if (!Float.isFinite(margin)) {
            throw new IllegalArgumentException("Non-finite fur bounds");
        }
        SkinningControl skin = source.isAnimated() ? findSkin(owner) : null;
        if (skin != null && skin.isEnabled()) {
            if (skinBounds == null || skinBounds.armature != skin.getArmature()) {
                skinBounds = new FurSkinBounds(source, skin.getArmature());
            }
            skinBounds.update(owner, margin);
            padding = margin;
        } else if (margin != padding || skinBounds != null) {
            skinBounds = null;
            BoundingVolume expanded = source.getBound().clone();
            if (expanded instanceof BoundingBox) {
                BoundingBox box = (BoundingBox) expanded;
                box.setXExtent(box.getXExtent() + margin);
                box.setYExtent(box.getYExtent() + margin);
                box.setZExtent(box.getZExtent() + margin);
            } else if (expanded instanceof BoundingSphere) {
                BoundingSphere sphere = (BoundingSphere) expanded;
                sphere.setRadius(sphere.getRadius() + margin);
            }
            owner.setModelBound(expanded);
            padding = margin;
        }
        if (finsEnabled && fins == null && lod == 0 && margin > 0f) {
            fins = new FurFins(owner, source);
        }
    }

    private static SkinningControl findSkin(Geometry owner) {
        for (Spatial node = owner; node != null; node = node.getParent()) {
            SkinningControl control = node.getControl(SkinningControl.class);
            if (control != null) {
                return control;
            }
        }
        return null;
    }

    @Override
    protected void controlRender(RenderManager manager, ViewPort view) {
        if (shells == null) {
            return;
        }
        if (lodDistance > 0f) {
            float distance = spatial.getWorldBound().distanceToEdge(view.getCamera().getLocation());
            while (lod < 3 && distance > lodDistance * (1 << lod)) {
                lod++;
            }
            while (lod > 0 && distance < 0.9f * lodDistance * (1 << (lod - 1))) {
                lod--;
            }
        }
        if (fins != null && lod == 0 && padding > 0f && ((Geometry) spatial).getLodLevel() == 0) {
            fins.enqueue(view);
        }
    }

    @Override
    public void cloneFields(Cloner cloner, Object original) {
        super.cloneFields(cloner, original);
        source = cloner.clone(source);
        shells = cloner.clone(shells);
        fins = null;
        skinBounds = null;
        padding = -1f;
        lod = 0;
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        super.write(exporter);
        OutputCapsule out = exporter.getCapsule(this);
        out.write(layers, "layers", DEFAULT_LAYERS);
        out.write(finsEnabled, "fins", true);
        out.write(lodDistance, "lodDistance", 0f);
        out.write(source, "source", null);
        out.write(shells, "shells", null);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        super.read(importer);
        InputCapsule in = importer.getCapsule(this);
        setLayers(in.readInt("layers", DEFAULT_LAYERS));
        finsEnabled = in.readBoolean("fins", true);
        setLodDistance(in.readFloat("lodDistance", 0f));
        source = (Mesh) in.readSavable("source", null);
        shells = (Mesh) in.readSavable("shells", null);
    }
}
