package com.jme3.foliage;

import com.jme3.asset.AssetManager;
import com.jme3.material.Material;

/**
 * Creates optional foliage materials without changing existing PBR materials.
 * 第一步：将 jme3-foliage-materials 加入游戏的运行时依赖。
 * 第二步：Material leaves = FoliageMaterials.create(assets, Kind.LEAF);
 * 第三步：leaves.setTexture("BaseColorMap", assets.loadTexture("Textures/Leaves.png"));
 * 第四步：把材质赋给几何体，并向 FoliageWindState 注册它以驱动风动。
 * Alternatively construct a Material with DEFINITION directly; shader declarations
 * belong to that J3MD. All changes/registration must occur on the scene update thread.
 * Defaults: opaque cutout, two-sided, nonmetallic, wind disabled until configured,
 * distance fade effectively disabled. Existing Lightmap/GI parameters are retained.
 * Actual mesh bounds must include maximum wind displacement for correct culling.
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
        return material;
    }
}
