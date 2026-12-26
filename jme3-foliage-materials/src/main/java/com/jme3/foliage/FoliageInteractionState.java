package com.jme3.foliage;

import com.jme3.app.Application;
import com.jme3.app.SimpleApplication;
import com.jme3.app.state.BaseAppState;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.scene.Geometry;
import com.jme3.scene.Spatial;
import com.jme3.shader.VarType;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureImage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * One camera-centered, 32-unit XZ contact field per renderer. The first 32
 * enabled spheres in tree order affect nearby foliage. A cell stores one
 * contact height. No physics control, instance rewrite or GPU readback.
 * <pre>{@code
 * // 第一步：在更新线程给草材质启用交互。根部权重沿用风摆，包围盒要留出弯曲余量。
 * grass.setBoolean("FoliageInteraction", true);
 * grass.setFloat("InteractionBend", 0.35f);
 * grass.setFloat("InteractionPress", 0.2f);
 * // 第二步：将球挂到角色脚部或车辆上，在场景加载后挂载一次。
 * actor.addControl(new FoliageInteractorControl());
 * FoliageInteractionState field = new FoliageInteractionState();
 * stateManager.attach(field);
 * // 第三步：运行中增删挂点后调用 field.refresh()。禁用或卸载会恢复普通风摆。
 * field.setEnabled(false);
 * stateManager.detach(field);
 * }</pre>
 * Interaction defaults off. Without compute support or this state, ordinary
 * wind remains active. Use refresh after scene edits, never once per frame.
 * Disable the state before exporting a live game scene to clear the runtime
 * texture, then enable it again. SDK previews operate on a separate copy.
 */
public final class FoliageInteractionState extends BaseAppState {
    private static final int SIZE = 256;
    private static final int LIMIT = 32;
    private static final float PITCH = 32f / SIZE;
    private final List<Contact> contacts = new ArrayList<>();
    private final Vector4f[] spheres = new Vector4f[LIMIT];
    private final Vector4f[] starts = new Vector4f[LIMIT];
    private final Vector4f previous = new Vector4f();
    private final Vector4f grid = new Vector4f();
    private final Spatial root;
    private Material compute;
    private TextureImage image;
    private Texture2D atlas;
    private final Set<Material> receivers = Collections.newSetFromMap(new IdentityHashMap<>());
    private boolean bound;
    private int idleFrames;
    private float residual;
    private float decay;
    private boolean dirty;

    private static final class Contact {
        final FoliageInteractorControl control;
        final Vector3f last = new Vector3f();
        boolean valid;

        Contact(FoliageInteractorControl control) {
            this.control = control;
        }
    }

    /** Uses the SimpleApplication root. */
    public FoliageInteractionState() {
        this(null);
    }

    /** Restricts both sources and receivers to a subtree, including its root. */
    public FoliageInteractionState(Spatial root) {
        this.root = root;
        for (int i = 0; i < LIMIT; i++) {
            spheres[i] = new Vector4f();
            starts[i] = new Vector4f();
        }
    }

    /**
     * Requests a single rescan on the next render. Call after changing the
     * receiver set or adding or removing sources. Existing bindings are reused.
     */
    public void refresh() {
        dirty = true;
    }

    @Override
    protected void initialize(Application app) {
        if (root == null && !(app instanceof SimpleApplication)) {
            throw new IllegalArgumentException("Supply the contact source root");
        }
    }

    @Override
    protected void onEnable() {
        previous.set(0, 0, 0, 0);
        idleFrames = 0;
        residual = 0f;
        refresh();
    }

    @Override
    public void update(float tpf) {
        decay = (float) Math.exp(-4f * Math.max(0f, tpf));
    }

    private void discover() {
        contacts.clear();
        Set<Material> selected = Collections.newSetFromMap(new IdentityHashMap<>());
        Spatial source = root != null ? root : ((SimpleApplication) getApplication()).getRootNode();
        source.depthFirstTraversal(node -> {
            if (node instanceof Geometry) {
                Material material = ((Geometry) node).getMaterial();
                if (material != null && FoliageMaterials.DEFINITION.equals(material.getMaterialDef().getAssetName())
                        && Boolean.TRUE.equals(material.getParamValue("FoliageInteraction"))
                        && !Boolean.TRUE.equals(material.getParamValue("BillboardCard"))) {
                    selected.add(material);
                }
            }
            for (int i = 0; i < node.getNumControls(); i++) {
                var control = node.getControl(i);
                if (control instanceof FoliageInteractorControl) {
                    contacts.add(new Contact((FoliageInteractorControl) control));
                }
            }
        });
        for (Material material : receivers) {
            if (!selected.contains(material) && atlas != null && material.getParamValue("FoliageContactMap") == atlas) {
                material.clearParam("FoliageContactMap");
            }
        }
        receivers.clear();
        receivers.addAll(selected);
        bound = false;
        dirty = false;
    }

    private int collect() {
        int count = 0;
        for (Contact contact : contacts) {
            var control = contact.control;
            Spatial node = control.getSpatial();
            if (node == null || !control.isEnabled() || count == LIMIT) {
                contact.valid = false;
                continue;
            }
            Vector3f end = node.getWorldTranslation();
            // Do not draw a trail across a teleport.
            Vector3f start = contact.valid && contact.last.distanceSquared(end) < 16f ? contact.last : end;
            spheres[count].set(end.x, end.y, end.z, control.getRadius());
            starts[count].set(start.x, start.y, start.z, control.getStrength());
            contact.last.set(end);
            contact.valid = true;
            count++;
        }
        return count;
    }

    @Override
    public void render(RenderManager manager) {
        if (manager == null || manager.getRenderer() == null) {
            return;
        }
        var renderer = manager.getRenderer();
        var caps = renderer.getCaps();
        if (!caps.contains(Caps.ComputeShader) && !caps.contains(Caps.OpenGL43)) {
            return;
        }
        if (dirty) {
            discover();
        }
        int count = collect();
        if (receivers.isEmpty()) {
            previous.set(0, 0, 0, 0);
            return;
        }
        if (count == 0 && idleFrames >= 2 && bound) {
            return;
        }
        if (count > 0) {
            idleFrames = 0;
            residual = 1f;
        } else {
            residual *= decay;
            if (residual < 0.0001f) {
                // Clear both time slices before sleeping, so motion vectors also settle.
                idleFrames++;
            }
        }
        if (compute == null) {
            compute = new Material(getApplication().getAssetManager(), "Common/MatDefs/Foliage/Interaction.j3md");
            atlas = new Texture2D(SIZE, 2 * SIZE + 1, Image.Format.RGBA32F);
            atlas.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
            atlas.setMagFilter(Texture.MagFilter.Nearest);
            image = new TextureImage(atlas, TextureImage.Access.ReadWrite);
            compute.setParam("Field", VarType.Image2D, image);
        }
        Vector3f eye = getApplication().getCamera().getLocation();
        grid.set((float) Math.floor(eye.x / PITCH) - SIZE / 2,
                (float) Math.floor(eye.z / PITCH) - SIZE / 2, SIZE, PITCH);
        image.setUpdateNeeded();
        compute.setVector4("Grid", grid);
        compute.setVector4("PreviousGrid", previous);
        compute.setParam("Spheres", VarType.Vector4Array, spheres);
        compute.setParam("Starts", VarType.Vector4Array, starts);
        compute.setInt("Count", count);
        compute.setFloat("Decay", idleFrames > 0 ? 0f : decay);
        renderer.resourceBarrier(RGIBarrier.STORAGE_IMAGE);
        compute.dispatchCompute(manager, SIZE / 8, SIZE / 8, 1);
        renderer.resourceBarrier(RGIBarrier.STORAGE_IMAGE | RGIBarrier.SAMPLED_TEXTURE);
        previous.set(grid);
        if (!bound) {
            // A forced renderer override would bypass the deferred pipeline for the whole view.
            for (Material material : receivers) {
                if (material.getParamValue("FoliageContactMap") != atlas) {
                    material.setTexture("FoliageContactMap", atlas);
                }
            }
            bound = true;
        }
    }

    private void unbind() {
        for (Material material : receivers) {
            if (bound && material.getParamValue("FoliageContactMap") == atlas) {
                material.clearParam("FoliageContactMap");
            }
        }
        bound = false;
        receivers.clear();
    }

    @Override
    protected void onDisable() {
        unbind();
        contacts.clear();
    }

    @Override
    protected void cleanup(Application app) {
        if (atlas != null) {
            atlas.getImage().dispose();
            atlas = null;
            image = null;
            compute = null;
        }
    }
}
