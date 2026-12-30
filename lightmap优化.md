# Lightmap 实时调节与无损存储

## 实时调节静态间接光强度与颜色，保留 Draw 记录复用

引擎和 SDK 源码已接入。旧场景默认采用 1 倍白色，原有资产可以直接读取。见 [LM1 验收记录](docs/validation/2026-12-30-lightmap-lm1.md)。SDK 由用户构建，本轮只对相关源码和独立控件做了检查。

### 使用方式与作用范围

在 SceneComposer 的 `Baked Lightmaps` 面板调整以下场景级参数。

| 参数 | 默认值 | 行为 |
| --- | --- | --- |
| `Intensity` | `1.0` | 非负有限值。设为 0 关闭贴图贡献，设为 1.5 将间接光放大到 1.5 倍 |
| `Red / Green / Blue` | 白色 | 用线性 RGB 对间接光调色，不参与透明度计算 |

拖动时实时预览，支持撤销和重做。保存到 `WorldSettings` 后，Java 加载场景自动生效。旧场景、没有场景设置的视口和恢复默认值时均使用白色乘数 `(1, 1, 1)`。

- 覆盖 Radiosity 和 Probe GI 生成的静态间接光 Lightmap，包括普通和方向性贴图。使用同一采样路径的静态 LOD 保持一致。
- 保留直接光、独立烘焙直接光层、阴影、动态物体的 Light Probe 和 RayFlux 原有行为。强度为 0 时仍保持静态接收体身份，不能切换到实时 Probe。
- 乘数作用于间接光贴图已经合成的 RGB，无法单独改变其中某一盏灯的贡献。改变遮挡、反弹次数或光照分布仍需重烘焙。

### 示例

```java
// 第一步：在应用线程上获取场景中的 WorldSettings。
WorldSettings world = scene.getControl(WorldSettings.class);
if (world == null) {
    world = new WorldSettings();
    scene.addControl(world);
}
// 第二步：调整线性 RGB 和强度，SceneServicesState 自动同步主视口。
world.setLightmapIndirect(1.5f, new ColorRGBA(1f, 0.8f, 0.6f, 1f));
// 第三步：需要恢复时设回 1 倍白色。
world.setLightmapIndirect(1f, ColorRGBA.White);
```

独立管理的视口应在渲染前调用 `WorldSettings.applyLightmapIndirect(view, world)`。切换到无配置场景时传入 null 恢复。SDK 的 Reset indirect light 对应 1 倍白色。滑条范围为强度 0–4 和 RGB 0–2，输入框支持更大有限值。一次拖动生成一次撤销，场景保存时一起写入。

### 实现范围

- [x] 在 SDK 的 `EditorLightmapPanel.java` 增加控制项。通过渲染线程更新当前场景，拖动期间避免逐个修改材质或重建场景服务。
- [x] 在 [WorldSettings.java](jme3-core/src/main/java/com/jme3/post/WorldSettings.java) 添加字段、校验、序列化和缺省值。参考 [SceneServicesState.java](jme3-core/src/main/java/com/jme3/app/SceneServicesState.java) 的 Lightmap 设置同步流程，切换场景或视口时重新应用或恢复默认值。
- [x] 在 CPU 端预先合并 `linearRGB(Indirect Color) × Indirect Intensity`。通过 [UniformBinding.java](jme3-core/src/main/java/com/jme3/shader/UniformBinding.java) 和 [UniformBindingManager.java](jme3-core/src/main/java/com/jme3/shader/UniformBindingManager.java) 增加自动绑定 `GiLightmapMultiplier`，对应 GLSL 的 `g_GiLightmapMultiplier`。在相关 Technique 的 `WorldParameters` 注册，核对 Forward、GBuffer 和延迟光照的实际采样位置。无需逐个修改用户的 `.j3m`。
- [x] 在 [ProbeSampling.glsllib](jme3-core/src/main/resources/Common/ShaderLib/GI/ProbeSampling.glsllib) 的 `giSampleIrradiance` 中，仅对静态 Lightmap 最终的间接辐照度乘一次 RGB 系数。普通采样和虚拟纹理共用，方向响应沿用原公式，保留覆盖率 Alpha、天空数据和方向纹理。排除离线反弹采集，防止强度重复写入烘焙结果。

### Draw 记录复用约束

运行时调参只更新动态 Uniform 值。不要通过 `Material.setFloat()` 遍历修改材质，也不要随强度切换宏、Shader 变体、Pipeline 或纹理绑定。直接手动写入一个带 `g_` 前缀的 Uniform 并不会自动获得缓存回放时的更新能力。

已接入以下自动绑定路径，驱动与缓存实现保持原样。固定宏 `GI_LIGHTMAP_ADJUST` 仅在已有 `STATIC_PROBE_LIGHTMAP` 分支内生效。自定义材质需要在对应的 WorldParameters 声明 `GiLightmapMultiplier`，并在 Defines 加入该固定宏。没有声明的旧材质继续使用原行为。

1. [RenderManager.updatePreparedUniformBindings](jme3-core/src/main/java/com/jme3/renderer/RenderManager.java) 为已准备的 Draw 更新自动绑定值。
2. [VulkanLegacyAdapter.java](jme3-vulkan/src/main/java/com/jme3/renderer/vulkan/VulkanLegacyAdapter.java) 的单次 Draw 和多次绘制序列都要验证。检查新参数能否进入 `retainedAutomatic.bindings`，避免只更新首次录制或仅依赖 `LIVE_MATERIAL_GLOBALS`。
3. [VulkanParameterStaging.java](jme3-vulkan/src/main/java/com/jme3/renderer/vulkan/VulkanParameterStaging.java) 检查自动参数选取、更新和上传。缓存命中时要能读到新值，切换视口不能沿用上一场景的乘数。

### 无损压缩和旧资产迁移

新保存的嵌入式线性 RGBA16F Lightmap 使用 `LightmapImage`。每个 256 KiB 块独立重排字节平面并用 Deflate 压缩，压不小的块直接保存原值。加载时验证长度和 CRC。常驻贴图仍使用相同的像素格式、采样设置以及 mip 链。没有降低显存预算。主图、直射层和单独的方向图均适用。旧的 Texture2D 根类型不变。

- 新版可读取普通旧 J3O 和 v1–v3 页包。对旧 Lightmap 调用 `PagePack.build` 会在后台构建 v4 包，写入完整文件后原子替换。DDS 页包保持原格式。
- VT 采样仍用原有材质和纹理池。v4 记录各页压缩长度，工作线程只读取所需页，解压并核验该页 CRC。无需额外的片元解码、纹理槽或宏。方向图和直接光层沿用各自的常驻路径。
- 可在 jme3-examples 的运行时类路径上执行 `java jme3test.light.CompressLightmaps assets/GI/Lightmaps out/Lightmaps`。输入应只包含 Lightmap J3O 和对应页包。工具逐一重载校验，在新的目标文件夹下保留相对路径，按原页大小重建已有 VT 包，不会自动启用 VT。检测到失效旧包时先用项目的 VT 转换命令重建该包，再运行迁移。失败时保留源目录和打印出的暂存目录供检查。
- 新格式需要配套新版引擎。只在检查成功后把输出用于新版工程。保留原始文件以便回到旧引擎，避免新旧版本交替覆盖同一个资源目录。

### 验证和剩余工作

运行 `gradlew :jme3-examples:directionalProbeLightmapSmoke` 可验证方向图和强度、颜色及恢复后的 HDR 值。`-Djme.vulkan.preparedDrawDiagnostics=true` 在另开的诊断进程中使用，勿用带诊断或读图的窗口测量稳态 FPS。实际运行数据和未覆盖项见 [LM1 验收记录](docs/validation/2026-12-30-lightmap-lm1.md)。

仍需在用户构建的 SDK 中复核实际场景的撤销、重做、关闭和重开。没有对所有自定义材质、动态角色与 LOD 切换、多视口组合进行穷举，也未采集全部 Pipeline 创建数和参数上传字节量。
