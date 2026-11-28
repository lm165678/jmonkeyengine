package com.jme3.environment;

import com.jme3.asset.AssetManager;
import com.jme3.light.SkyLight;

/**
 * Compatibility control retaining the old SkyLight return type, J3O field names
 * and parent-scoped lifetime. With no paired SkyControl, the original sky
 * spatial is captured exactly as before; no atmosphere LUTs are introduced.
 * New code should use {@link EnvironmentLightControl}.
 * <pre>{@code
 * // 第一步：旧手工天空仍可添加此控制器；旧 J3O 加载时也会恢复它。
 * SkyLightControl lighting = new SkyLightControl(assetManager);
 * sky.addControl(lighting);
 * rootNode.attachChild(sky);
 * // 第二步：原地修改纹理后显式请求捕获；已有 GI 需要单独重烘焙。
 * lighting.requestRebake();
 * // 第三步：禁用后移除该照明注册；重新启用恢复原有父节点作用域。
 * lighting.setEnabled(false);
 * lighting.setEnabled(true);
 * }</pre>
 * Call attachment, enable changes and capture requests on the render thread
 * before geometric updates. GPU resources belong to the capture operation;
 * captured textures remain owned by the light's saved data.
 * @deprecated use {@link EnvironmentLightControl}
 */
@Deprecated
public final class SkyLightControl extends EnvironmentLightControl {
    /** Creates a serializable legacy control without changing historical load defaults. */
    public SkyLightControl() {
        super(null, new SkyLight());
    }

    /**
     * Creates a legacy-compatible on-demand environment control.
     * @param assets capture material asset manager, not null
     */
    public SkyLightControl(AssetManager assets) {
        super(java.util.Objects.requireNonNull(assets), new SkyLight());
    }

    /** Returns the compatibility SkyLight; see the class usage example. */
    @Override
    public SkyLight getLight() {
        return (SkyLight) super.getLight();
    }

    @Override
    protected String getLightStorageName() {
        return "skyLight";
    }
}