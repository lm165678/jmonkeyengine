package com.jme3.commonmats;

/**
 * Asset keys for optional, opaque PBR presets. Include jme3-common-mats
 * on the runtime classpath. The presets use the core PBR lighting techniques
 * and require scene lighting. No global renderer settings are changed.
 * Load and assign materials on the application thread. Keep the original
 * material to restore it, or use the core PBR definition directly when
 * distributing a game without this library.
 *
 * <pre>{@code
 * // 第一步：在 simpleInitApp 中保留原材质。
 * Material original = geometry.getMaterial();
 * // 第二步：加载预设，按需修改当前实例。
 * Material matte = assetManager.loadMaterial(CommonMaterials.MATTE);
 * matte.setColor("BaseColor", new ColorRGBA(0.7f, 0.25f, 0.1f, 1f));
 * geometry.setMaterial(matte);
 * // 第三步：切换到金属预设，或在结束预览时恢复原材质。
 * geometry.setMaterial(assetManager.loadMaterial(CommonMaterials.POLISHED_METAL));
 * geometry.setMaterial(original);
 * }</pre>
 */
public final class CommonMaterials {
    /** Neutral nonmetal with roughness 0.85. */
    public static final String MATTE = "Common/Materials/CommonMats/Matte.j3m";

    /** Neutral metal with roughness 0.2. */
    public static final String POLISHED_METAL = "Common/Materials/CommonMats/PolishedMetal.j3m";

    private CommonMaterials() {
    }
}
