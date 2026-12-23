package com.jme3.scene;

import com.jme3.renderer.Camera;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * An abstract class for implementations that perform grouping of geometries
 * via instancing or batching.
 * 
 * @author Kirill Vainer
 */
public abstract class GeometryGroupNode extends Node {
    private transient Spatial[] renderSource;
    private transient List<Spatial> renderChildren;

    void invalidateRenderChildren() {
        renderSource = null;
        renderChildren = null;
    }

    /**
     * Returns a borrowed view for queue and motion traversal on the scene thread.
     * Only ordinary grouped geometries are omitted. Subclasses may implement
     * their own culling. Child list edits replace the SafeArrayList snapshot,
     * while group membership edits invalidate this view explicitly.
     * <pre>{@code
     * // 第一步：构建实例后，渲染遍历只取批次及仍需独立处理的子物体。
     * plants.instance();
     * for (Spatial child : plants.getRenderChildren()) {
     *     renderManager.renderScene(child, viewPort);
     * }
     * // 第二步：编辑或保存场景仍用 getChildren() 访问全部源物体。
     * List<Spatial> authored = plants.getChildren();
     * }</pre>
     * @return current draw children in scene order, valid until the next edit
     */
    public final List<Spatial> getRenderChildren() {
        if (getChildren() != children) {
            return getChildren();
        }
        Spatial[] source = children.getArray();
        if (source != renderSource) {
            ArrayList<Spatial> visible = new ArrayList<>();
            for (Spatial child : source) {
                if (child.getClass() == Geometry.class && ((Geometry) child).isGrouped()) {
                    child.setLastFrustumIntersection(Camera.FrustumIntersect.Outside);
                } else {
                    visible.add(child);
                }
            }
            renderChildren = Collections.unmodifiableList(visible);
            renderSource = source;
        }
        return renderChildren;
    }
    
    public static int getGeometryStartIndex(Geometry geom) {
        return geom.startIndex;
    }
    
    protected static void setGeometryStartIndex(Geometry geom, int startIndex) {
        if (startIndex < -1) {
            throw new AssertionError();
        }
        geom.startIndex = startIndex;
    }
    
    /**
     * Construct a <code>GeometryGroupNode</code>
     */
    public GeometryGroupNode() {
        super();
    }

    /**
     * Construct a <code>GeometryGroupNode</code>
     * 
     * @param name The name of the GeometryGroupNode.
     */
    public GeometryGroupNode(String name) {
        super(name);
    }
    
    /**
     * Called by {@link Geometry geom} to specify that its world transform
     * has been changed.
     * 
     * @param geom The Geometry whose transform changed.
     */
    public abstract void onTransformChange(Geometry geom);

    /**
     * Called when a grouped geometry's world bound needs to be refreshed.
     * The bound has not necessarily been recomputed yet. This notification
     * includes changes to the model bound as well as transform changes.
     *
     * <p>The default implementation does nothing.</p>
     *
     * @param geom the geometry whose world bound was invalidated
     */
    public void onBoundChange(Geometry geom) {
    }
    
    /**
     * Called by {@link Geometry geom} to specify that its 
     * {@link Geometry#setMaterial(com.jme3.material.Material) material}
     * has been changed.
     * 
     * @param geom The Geometry whose material changed.
     * 
     * @throws UnsupportedOperationException If this implementation does
     * not support dynamic material changes.
     */
    public abstract void onMaterialChange(Geometry geom);
    
    /**
     * Called by {@link Geometry geom} to specify that its 
     * {@link Geometry#setMesh(com.jme3.scene.Mesh) mesh}
     * has been changed.
     * 
     * This is also called when the geometry's 
     * {@link Geometry#setLodLevel(int) lod level} changes.
     * 
     * @param geom The Geometry whose mesh changed.
     * 
     * @throws UnsupportedOperationException If this implementation does
     * not support dynamic mesh changes.
     */
    public abstract void onMeshChange(Geometry geom);
    
    /**
     * Called by {@link Geometry geom} to specify that it
     * has been unassociated from its <code>GeometryGroupNode</code>.
     * 
     * Unassociation occurs when the {@link Geometry} is 
     * {@link Spatial#removeFromParent() detached} from its parent
     * {@link Node}.
     * 
     * @param geom The Geometry which is being unassociated.
     */
    public abstract void onGeometryUnassociated(Geometry geom);
}
