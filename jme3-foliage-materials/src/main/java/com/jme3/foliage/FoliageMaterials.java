package com.jme3.foliage;

import com.jme3.asset.AssetManager;
import com.jme3.material.Material;

/**
 * Creates optional foliage materials without changing existing PBR materials.
 * 第一步：将 jme3-foliage-materials 加入游戏的运行时依赖。
 * 第二步：Material leaves = FoliageMaterials.create(assets, Kind.LEAF);
 * 第三步：leaves.setTexture("BaseColorMap", assets.loadTexture("Textures/Leaves.png"));
 * 第四步：把材质赋给几何体，并向 FoliageWindState 注册它以驱动风动。
 * <pre>{@code
 * // 第一步：导入的 Z-up 模型使用本地 Z 轴计算根部权重，旧材质默认仍为 Y。
 * Material leaves = FoliageMaterials.create(assetManager, Kind.LEAF);
 * leaves.setVector3("WindHeightAxis", Vector3f.UNIT_Z.clone());
 * // 第二步：按网格本地坐标设置树根与树高，不能填写缩放后的世界高度。
 * leaves.setFloat("WindRootHeight", 0f);
 * leaves.setFloat("WindHeight", 127221.68f);
 * // 第三步：注册实际使用的材质；正常/阴影/深度/运动技术共用同一风动函数。
 * geometry.setMaterial(leaves);
 * FoliageWindState wind = new FoliageWindState();
 * stateManager.attach(wind);
 * wind.add(leaves);
 * wind.setWind(new Vector3f(1, 0, 0), 0.1f, 1f, 0.35f);
 * // 第四步：WindHeightAxis 设回 UNIT_Y 恢复旧高度轴；强度设为 0 恢复静止。
 * // 草的 FoliageRootFromUV=true 时仍使用 UV.y，不使用高度轴。
 * }</pre>
 * The optional leaf response adjusts linear albedo and dielectric highlights.
 * Its color controls default to one. Distance attenuation is opt-in and the
 * default specular end distance is 100 world units. WindVertexRed independently
 * selects mesh red weights for wind and contact. Leave it off without colors.
 * <pre>{@code
 * // 第一步：启用叶片调色和掠射角高光过滤。草可以单独关闭距离衰减。
 * leaves.setBoolean("LeafResponse", true);
 * leaves.setFloat("LeafSaturation", 0.8f);
 * leaves.setFloat("LeafBlueScale", 0.9f);
 * leaves.setFloat("LeafGain", 1f);
 * leaves.setFloat("LeafReflectance", 0.4f);
 * leaves.setBoolean("LeafDistanceResponse", true);
 * leaves.setFloat("LeafSpecularEnd", 100f);
 * // 第二步：仅在顶点红色通道存有权重时启用。交互状态单独挂载。
 * leaves.setBoolean("WindVertexRed", true);
 * leaves.setBoolean("FoliageInteraction", true);
 * // 第三步：将三个独立开关 LeafResponse、WindVertexRed、FoliageInteraction 设回 false。
 * }</pre>
 * For contact setup see {@link FoliageInteractionState} and {@link FoliageInteractorControl}.
 * Alternatively construct a Material with DEFINITION directly; shader declarations
 * belong to that J3MD. All changes/registration must occur on the scene update thread.
 * Defaults: opaque cutout, two-sided, nonmetallic, wind disabled until configured,
 * distance fade effectively disabled. Existing Lightmap/GI parameters are retained.
 * Actual mesh bounds must include maximum wind displacement for correct culling.
 * WindHeightAxis defaults to local +Y; nonzero axes are normalized in the shader,
 * and a zero vector falls back to +Y. WindRootHeight/WindHeight use mesh-local
 * units along this axis. WindStrength remains a world-space displacement.
 * Eligible live probe GI uses the renderer's existing deferred receiver path,
 * including its full/half-resolution policy. Forward rendering, static Lightmaps,
 * local reflection probes and incompatible GI batches retain material evaluation.
 * The internal DeferredGiPayload/DeferredGiInLighting parameters must remain unset
 * by applications; the renderer supplies and restores them for each draw.
 * <pre>{@code
 * // 第一步：加载使用本库材质的场景，照常挂到 rootNode；不需要逐材质启用 GI。
 * rootNode.attachChild(assetManager.loadModel("Scenes/Forest.j3o"));
 * // 第二步：按需在场景已有的 WorldSettings 上选择半分辨率 GI，默认关闭。
 * // worldSettings.setHalfResolutionProbeGi(true);
 * // 第三步：设回 false 恢复全分辨率；Forward 路径自动使用材质内采样。
 * // worldSettings.setHalfResolutionProbeGi(false);
 * }</pre>
 */
public final class FoliageMaterials {
    public static final String DEFINITION = "Common/MatDefs/Foliage/FoliagePBRLighting.j3md";

    public enum Kind {
        LEAF, GRASS, BARK
    }

    private FoliageMaterials() {
    }

    public static Material create(AssetManager assets, Kind kind) {
        Material material = new Material(assets, DEFINITION);
        material.setFloat("Metallic", 0f);
        material.setFloat("Roughness", kind == Kind.BARK ? 0.9f : 0.65f);
        material.setFloat("AlphaDiscardThreshold", 0.5f);
        material.setFloat("FoliageTransmission", kind == Kind.BARK ? 0f : 0.4f);
        material.setBoolean("FoliageRootFromUV", kind == Kind.GRASS);
        material.setFloat("WindFlutter", kind == Kind.BARK ? 0f : 0.15f);
        return material;
    }

    /**
     * Configures a two-mesh tree without splitting branches or individual leaves.
     * Both meshes must use the same local height coordinates and accumulated
     * transform. Height is a local range above rootHeight, not a world-space size.
     * The shared spatial field approximates branch motion; it does not infer
     * branch pivots or anatomical leaf roots from arbitrary texture UVs.
     * <pre>{@code
     * // 第一步：两个 Mesh 都使用本库材质；保留原来的纹理设置。
     * Material leaves = FoliageMaterials.create(assetManager, Kind.LEAF);
     * Material bark = FoliageMaterials.create(assetManager, Kind.BARK);
     * // 第二步：统一高度轴、树根和高度范围。Z-up 导入模型使用 UNIT_Z。
     * FoliageMaterials.configureTreeWind(leaves, bark, Vector3f.UNIT_Z, 0f, 127221.68f);
     * // 第三步：把两个材质赋回各自 Geometry，并注册到同一个风场。
     * wind.add(leaves);
     * wind.add(bark);
     * wind.setWind(Vector3f.UNIT_X, 0.1f, 1f, 0.35f);
     * // 第四步：需要静止时将 WindStrength 设为 0；setEnabled(false) 保留当前姿态。
     * }</pre>
     * Root zone defaults to 15 percent of tree height. Bark has no leaf flutter;
     * leaves add spatially varying flutter. Both share height-based branch motion.
     * Configure on the application update thread; no per-frame material edits or
     * extra draw calls are introduced. Mesh bounds must include wind displacement.
     * Existing materials keep their saved values until this helper is called.
     *
     * @param leaves foliage material used by the leaf mesh
     * @param bark distinct foliage material used by the bark mesh
     * @param heightAxis nonzero finite axis in the common mesh-local frame
     * @param rootHeight coordinate of the tree base along the normalized axis
     * @param height positive finite local height range above the tree base
     */
    public static void configureTreeWind(Material leaves, Material bark,
            com.jme3.math.Vector3f heightAxis, float rootHeight, float height) {
        if (leaves == null || bark == null || leaves == bark
                || !DEFINITION.equals(leaves.getMaterialDef().getAssetName())
                || !DEFINITION.equals(bark.getMaterialDef().getAssetName())) {
            throw new IllegalArgumentException("Expected distinct foliage leaf and bark materials");
        }
        if (heightAxis == null || !Float.isFinite(heightAxis.x)
                || !Float.isFinite(heightAxis.y) || !Float.isFinite(heightAxis.z)
                || !Float.isFinite(heightAxis.lengthSquared()) || heightAxis.lengthSquared() == 0f
                || !Float.isFinite(rootHeight) || !Float.isFinite(height) || height <= 0f) {
            throw new IllegalArgumentException("Expected a finite nonzero axis and positive height range");
        }
        float seed = (Float) leaves.getParamValue("FoliageSeed");
        for (Material material : new Material[]{leaves, bark}) {
            material.setVector3("WindHeightAxis", heightAxis.normalize());
            material.setFloat("WindRootHeight", rootHeight);
            material.setFloat("WindHeight", height);
            material.setFloat("WindBendStart", 0.15f);
            material.setFloat("WindBranchStrength", 0.35f);
            material.setFloat("WindSpatialFrequency", 0.8f);
            material.setFloat("FoliageSeed", seed);
            material.setBoolean("FoliageRootFromUV", false);
        }
        leaves.setFloat("WindFlutter", 0.15f);
        bark.setFloat("WindFlutter", 0f);
    }
}
