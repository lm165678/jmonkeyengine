package com.jme3.light;

/**
 * Compatibility name for {@link EnvironmentLight}. Existing J3O class names,
 * capture fields and preview conversion remain readable. New code should use
 * EnvironmentLight and EnvironmentLightControl to configure illumination
 * independently of the visible sky.
 * <pre>{@code
 * // 第一步：旧场景可直接加载，原 SkyLightControl 和捕获数据继续有效。
 * rootNode.attachChild(assetManager.loadModel("Scenes/Legacy.j3o"));
 * // 第二步：旧的全局预览环境仍可显式转换；局部反射探针不要转换。
 * SkyLight legacy = SkyLight.fromEnvironment(oldEnvironment);
 * rootNode.addLight(legacy);
 * // 第三步：关闭贡献后恢复；背景不会随此选项变化。
 * legacy.setSourceMode(EnvironmentLight.SourceMode.Off);
 * legacy.setSourceMode(EnvironmentLight.SourceMode.FollowSky);
 * }</pre>
 * Mutations belong on the render thread. Existing static GI needs a separate
 * rebake after environment changes. Shared captured textures retain their
 * original resource owner.
 * @deprecated use {@link EnvironmentLight}
 */
@Deprecated
public class SkyLight extends EnvironmentLight {
    /** Creates a legacy-named light with the unchanged new-instance intensity. */
    public SkyLight() {
        setName("SkyLight");
    }

    /**
     * Converts a legacy global environment at unit intensity, retaining the
     * historical return type. See EnvironmentLight.fromEnvironment for full
     * registration, restoration and resource ownership usage.
     * @param source global environment capture, not a local reflection probe
     * @return independent light with shared captured texture and copied SH
     */
    public static SkyLight fromEnvironment(LightProbe source) {
        SkyLight result = new SkyLight();
        copyEnvironment(source, result);
        return result;
    }

    @Override
    public SkyLight clone() {
        return (SkyLight) super.clone();
    }
}