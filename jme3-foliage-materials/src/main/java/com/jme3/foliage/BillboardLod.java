package com.jme3.foliage;

import com.jme3.asset.AssetManager;
import com.jme3.bounding.BoundingSphere;
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.texture.Texture;

/**
 * Paired opaque foliage draws sharing a world pivot. The distant draw uses a
 * camera-facing upright quad. Depth, forward, deferred and velocity passes
 * use complementary dither masks. No blending or per-frame controls required.
 * Configure on the update thread before instancing. Use identical transforms
 * for each near/far pair and separate shared materials for different ranges.
 * Keep only the real tree as a shadow caster. Do not merge cards into a BatchNode
 * since that would remove their individual pivots.
 * <pre>{@code
 * // 第一步：给已有的近景 FoliagePBRLighting 材质设置过渡区，默认不开启。
 * BillboardLod.fadeOut(leaves, 170, 200);
 * trees.setDistanceCull(200);
 * // 第二步：创建共享贴片，原点与近景树根对齐。末项 0 表示不再淡出。
 * Mesh quad = BillboardLod.quad(12, 18, 0, 0, 1, 1);
 * Material far = BillboardLod.material(assets, colorMap, normalMap, 170, 200, 0);
 * InstancedNode cards = new InstancedNode("Far");
 * cards.setShadowMode(RenderQueue.ShadowMode.Receive);
 * Geometry card = new Geometry("Oak", quad);
 * card.setMaterial(far);
 * card.setLocalTransform(oak.getLocalTransform().clone());
 * cards.attachChild(card);
 * cards.instance();
 * rootNode.attachChild(cards);
 * // 第三步：关闭时移除远景组并恢复原有近景参数。无 GPUScene 时仍可使用普通实例化。
 * cards.removeFromParent();
 * leaves.clearParam("BillboardLod");
 * trees.setDistanceCull(-1);
 * }</pre>
 */
public final class BillboardLod {
    private BillboardLod() {
    }

    /** Enables a near mesh fade between two distances in world units. */
    public static void fadeOut(Material near, float start, float end) {
        check(start, end);
        near.setVector4("BillboardLod", new Vector4f(start, end, 0, 0));
    }

    private static void check(float start, float end) {
        if (!(start >= 0 && end > start && Float.isFinite(end))) {
            throw new IllegalArgumentException("Expected 0 <= start < end");
        }
    }

    /**
     * Creates an instanced card material. Use a linear tangent-space normal map
     * or null. A positive cutoff fades the last quarter of the viewing range.
     * Set the same DistanceCull on the card group to reject distant instances.
     */
    public static Material material(AssetManager assets, Texture color, Texture normal,
            float start, float end, float cutoff) {
        check(start, end);
        if (cutoff != 0 && (!Float.isFinite(cutoff) || cutoff * .75f < end)) {
            throw new IllegalArgumentException("Card fade ranges overlap");
        }
        Material mat = new Material(assets, "Common/MatDefs/Foliage/FoliagePBRLighting.j3md");
        mat.setBoolean("BillboardCard", true);
        mat.setVector4("BillboardLod", new Vector4f(start, end, 1, cutoff));
        mat.setBoolean("UseInstancing", true);
        mat.setTexture("BaseColorMap", color);
        if (normal != null) {
            mat.setTexture("NormalMap", normal);
        }
        mat.setFloat("AlphaDiscardThreshold", .4f);
        mat.setFloat("Roughness", .8f);
        mat.setFloat("Metallic", 0f);
        mat.setFloat("FoliageTransmission", 0f);
        mat.getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
        return mat;
    }

    /**
     * Makes a two-triangle card centered horizontally at its pivot. The UV
     * rectangle is (left, bottom, right, top). Reverse V for top-down atlases.
     */
    public static Mesh quad(float width, float height, float u0, float v0, float u1, float v1) {
        return quad(width, height, 0f, u0, v0, u1, v1);
    }

    /** Like {@link #quad(float,float,float,float,float,float)} with a vertical base offset. */
    public static Mesh quad(float width, float height, float bottom, float u0, float v0, float u1, float v1) {
        if (!(width > 0 && height > 0 && Float.isFinite(width) && Float.isFinite(height)
                && Float.isFinite(bottom) && u0 != u1 && v0 != v1)) {
            throw new IllegalArgumentException("Invalid billboard rectangle");
        }
        float x = width * .5f;
        float top = bottom + height;
        Mesh mesh = new Mesh();
        mesh.setBuffer(Type.Position, 3, new float[]{
            -x, bottom, 0, x, bottom, 0, x, top, 0, -x, top, 0
        });
        mesh.setBuffer(Type.Index, 3, new short[]{0, 1, 2, 0, 2, 3});
        mesh.setBuffer(Type.TexCoord, 2, new float[]{u0, v0, u1, v0, u1, v1, u0, v1});
        float hand = v1 < v0 ? -1f : 1f;
        mesh.setBuffer(Type.Normal, 3, new float[]{0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1});
        mesh.setBuffer(Type.Tangent, 4, new float[]{
            1, 0, 0, hand, 1, 0, 0, hand, 1, 0, 0, hand, 1, 0, 0, hand
        });
        // An axis-aligned planar bound would disappear when seen edge-on.
        mesh.setBound(new BoundingSphere((float) Math.hypot(x, Math.max(Math.abs(bottom), Math.abs(top))),
                new Vector3f()));
        mesh.setStatic();
        return mesh;
    }
}
