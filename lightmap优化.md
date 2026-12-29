# Lightmap 优化待办

## 实时调节静态间接光强度与颜色，保留 Draw 记录复用

**状态为待开发。** 目标是在 SDK 和游戏中直接调整已烘焙的间接光，无需重新烘焙、生成 UV2 或改写贴图。以下参数名和接入方式均为设计建议。

### 使用方式与作用范围

在 SceneComposer 的 `Baked Lightmaps` 面板增加两个场景级参数。

| 参数 | 默认值 | 行为 |
| --- | --- | --- |
| `Indirect Intensity` | `1.0` | 非负有限值。设为 0 关闭贴图贡献，设为 1.5 将间接光放大到 1.5 倍 |
| `Indirect Color` | 白色 | 用线性 RGB 对间接光调色，不参与透明度计算 |

拖动时实时预览，支持撤销和重做。保存到 `WorldSettings` 后，Java 加载场景自动生效。旧场景、没有场景设置的视口和恢复默认值时均使用白色乘数 `(1, 1, 1)`。

- 覆盖 Radiosity 和 Probe GI 生成的静态间接光 Lightmap，包括普通和方向性贴图。使用同一采样路径的静态 LOD 保持一致。
- 保留直接光、独立烘焙直接光层、阴影、动态物体的 Light Probe 和 RayFlux 原有行为。强度为 0 时仍保持静态接收体身份，不能切换到实时 Probe。
- 乘数作用于间接光贴图已经合成的 RGB，无法单独改变其中某一盏灯的贡献。改变遮挡、反弹次数或光照分布仍需重烘焙。

### 实施清单

- [ ] 在 SDK 的 `EditorLightmapPanel.java` 增加控制项。通过渲染线程更新当前场景，拖动期间避免逐个修改材质或重建场景服务。
- [ ] 在 [WorldSettings.java](jme3-core/src/main/java/com/jme3/post/WorldSettings.java) 添加字段、校验、序列化和缺省值。参考 [SceneServicesState.java](jme3-core/src/main/java/com/jme3/app/SceneServicesState.java) 的 Lightmap 设置同步流程，切换场景或视口时重新应用或恢复默认值。
- [ ] 在 CPU 端预先合并 `linearRGB(Indirect Color) × Indirect Intensity`。通过 [UniformBinding.java](jme3-core/src/main/java/com/jme3/shader/UniformBinding.java) 和 [UniformBindingManager.java](jme3-core/src/main/java/com/jme3/shader/UniformBindingManager.java) 增加自动绑定 `GiLightmapMultiplier`，对应 GLSL 的 `g_GiLightmapMultiplier`。在相关 Technique 的 `WorldParameters` 注册，核对 Forward、GBuffer 和延迟光照的实际采样位置。无需逐个修改用户的 `.j3m`。
- [ ] 在 [ProbeSampling.glsllib](jme3-core/src/main/resources/Common/ShaderLib/GI/ProbeSampling.glsllib) 的 `giSampleIrradiance` 中，仅对静态 Lightmap 最终的间接辐照度乘一次 RGB 系数。普通采样和虚拟纹理共用，方向响应沿用原公式，保留覆盖率 Alpha、天空数据和方向纹理。排除离线反弹采集，防止强度重复写入烘焙结果。

### Draw 记录复用约束

运行时调参只更新动态 Uniform 值。不要通过 `Material.setFloat()` 遍历修改材质，也不要随强度切换宏、Shader 变体、Pipeline 或纹理绑定。直接手动写入一个带 `g_` 前缀的 Uniform 并不会自动获得缓存回放时的更新能力。

优先复用现有自动绑定路径，目标是不改 VulkanDrv。以下是需要验证的路径，尚未证明新增参数可以零重录。

1. [RenderManager.updatePreparedUniformBindings](jme3-core/src/main/java/com/jme3/renderer/RenderManager.java) 为已准备的 Draw 更新自动绑定值。
2. [VulkanLegacyAdapter.java](jme3-vulkan/src/main/java/com/jme3/renderer/vulkan/VulkanLegacyAdapter.java) 的单次 Draw 和多次绘制序列都要验证。检查新参数能否进入 `retainedAutomatic.bindings`，避免只更新首次录制或仅依赖 `LIVE_MATERIAL_GLOBALS`。
3. [VulkanParameterStaging.java](jme3-vulkan/src/main/java/com/jme3/renderer/vulkan/VulkanParameterStaging.java) 检查自动参数选取、更新和上传。缓存命中时要能读到新值，切换视口不能沿用上一场景的乘数。

### 验收清单

- [ ] 用 TestGame 的 `Scenes/TestLightmap.j3o` 和已有 Probe GI 贴图，对照旧版、新版默认值、强度 0、1.5、非白色调色、恢复默认值。在线性 HDR 中隔离间接光检查倍率，保存并重载，确认贴图文件、UV2 和直接光不变。
- [ ] 在 OpenGL 与 Vulkan、Forward 与延迟路径连续拖动参数，检查静态物体、动态角色、LOD 切换和多视口。对比缓存开启与关闭时的同帧画面，排查旧值残留和重复相乘。
- [ ] 预热后分别测量固定值、连续调节和恢复默认值时的 Draw 复用命中率、重录次数、材质捕获次数、Pipeline 创建次数及参数上传量。排除首次编译和其他场景变化后，调参本身不应触发批量重录。
- [ ] 串行回归 TestSDFGI、TestSDFGI2、TestScene5（飞船）和 JungleFoliage，匹配相机与光照，覆盖静止、移动和转灯。报告同帧像素差、闪烁和预热后 FPS，分开记录 CPU 提交、GPU 执行与窗口呈现。

本条仅记录计划，尚无实现前后的画面、FPS 或 Draw 复用实测数据。
