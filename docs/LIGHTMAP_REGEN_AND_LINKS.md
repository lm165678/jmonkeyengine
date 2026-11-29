# Lightmap 手动重生成、链接实例保存与 SDK 高光参数同步

日期：2026-11-30。本文记录实现和验证，不表示已构建或安装 SDK。

## 使用流程

1. 先正常烘焙并保留 GI Light Probe Volume 的 Probe 数据。嵌入式、外部分块数据均可使用。
2. 将场景中普通物体切为 Dynamic，调整各 Volume 的 GI intensity，观察已有 Probe 数据的实时结果。
3. 展开 Baked Lightmaps，点击 **Apply / Regen Lightmaps**。任务读取当前各 Volume 强度，复用原 ProbeLightmapRegion / ProbeLightmapBaker 混合算法，为每个刚体接收体生成一张合成 Lightmap；不重新捕获或烘焙 Probe。
4. Mobility 保持不变。切回 Static 查看新图，Ctrl+S 保存场景；Ctrl+Z / Ctrl+Y 撤销和重做本次绑定与 UV2 变化。缺失 UV2 时沿用现有自动生成规则；骨骼、Morph、粒子不生成或修改。
5. 任务使用正常 GI 队列，重复点击会禁用，并可在进度中取消。关闭/切换场景、失败和取消会释放任务捕获资源并恢复超分/TAA。已有绑定在任务成功发布之前保持不变。任务中改变 Volume 数据、位置、强度或增删 Volume 会阻止发布旧快照的结果。

已有直接光照纹理、阴影 ID 和 Volume 的共享阴影快照保持不变，不重新捕获直接阴影。含直接数据的图保留原尺寸和 UV2；清除 UV2 后需要重新烘焙直接光，不能将旧直射图套在新的 UV2 上。没有旧直接数据时，本按钮不会新建直接光照/阴影数据。

已有接收体保持方向图的有无，不因 Directional indirect Lightmaps 播放开关而新增方向图。新接收体参考 Volume 已保存的方向烘焙选项；默认关闭。接缝平滑参考首个来源 Volume 的已保存烘焙选项，旧场景无该记录时沿用开启默认。多个来源具有不同历史烘焙配方时，无法从旧 Lightmap 资产中恢复每个接收体当年的配方，应统一设置后重新生成。

每次生成使用新的 UUID 文件路径，旧文件保留供撤销。没有新增 Lightmap 强度 uniform、纹理数组或逐 Volume 运行时采样；原来的天空通道、直接光图和可选方向图结构不变。

## Link 模型的场景独立保存

Lightmap 没有被写进 J3M。普通场景中，几何体的 ProbeLightmapControl 保存外部资产路径，UV2/拓扑随场景 J3O 中的网格保存。

原 AssetLinkNode.write 丢弃子物体，仅保存模型路径，read 时从共享模型重新加载。这导致场景烘焙后新增的绑定和 UV2 在重开时消失。

现在 AssetLinkNode 在场景 J3O 中保存接收体的实例覆盖：源 ModelKey、相对层级和名字、源网格签名、烘焙接收体/网格及 ProbeLightmapControl。重载时先加载源模型，再应用该实例的覆盖；源模型和其 J3M 不会被写回。两个场景或同一场景中的两个链接实例可以分别引用不同的 Lightmap。源模型已有的烘焙引用在没有场景覆盖时仍按原逻辑继承。

接收体身份在保存/重载后保持，供共享静态阴影快照引用；材质和局部放置从新加载的源模型取得。克隆、嵌套链接和清除覆盖均有回归检查。源层级/网格发生不匹配或源变为骨骼/Morph 时跳过旧覆盖并警告，避免将旧烘焙套到新对象上。

为保存生成 UV2 时发生的顶点拆分，本版保留烘焙接收体对应的网格，而不只是 UV 数组。因此场景文件可能增大；没有把一个物体的 GI 改成多份图。未烘焙的普通链接仍只保存原模型路径。已丢失引用的旧场景不能自动找回对应 UUID，需要使用已有 Probe 数据再执行一次 Regen，再保存。

## EnvironmentLight specular GI intensity 修复

参数位置：GI Light Probe Volume 的 Properties。默认 0.05；1 表示不缩减远处 EnvironmentLight 高光，0 表示在有效 GI 覆盖处去掉该部分高光。它与 EnvironmentLight 自身强度、GI diffuse intensity 及 GI specular occlusion 不同。修改无需烘焙。

历史引入点：引擎 `1b3148a1b`（2026-11-29 17:12:33 +08:00）和 SDK `2a8ef7313`（17:12:34）。GiProbeStreamer.registerVolume 读取初始系数，但 SDK GiPreview 后续只调用 setAppearance，没有同步该系数。游戏 SceneServicesState 已有持续同步。因此 SDK 属性改变后，已有预览图集继续使用初始化值；这不是刚才 Lightmap 分层回退留下的新 shader。

修复只在 GiPreview 的原更新循环增加 setEnvironmentSpecularIntensity，不改 shader 或参数含义。原版隔离预览测试能复现 0.05 -> 1 后仍为 0.05；修复版实际图集状态依次为 0.05、1、0，无须重载。

横杆 Static/Dynamic 的另一个线索：当前 TestScene2 的 null_62 是 Metallic=1 材质，多个 UV2 对应的旧 Lightmap 基础纹素读到零覆盖。静态覆盖来自 Lightmap alpha，动态来自 Probe 实时覆盖，可能导致环境缩减/遮蔽不同。此项是 CPU 纹素诊断，尚未完成该横杆实际 GPU 双路径的逐项隔离，不能说本次同步修复已解决其全部视觉差异。

## 验证与限制

- Java 11 目标的引擎源编译、SDK 本轮修改的定向编译通过；没有进行 SDK 构建/导出/安装/启动。
- AssetLinkLightmapTest 覆盖两个场景、同场景两个实例、共享源文件哈希不变、克隆/刷新隔离、清除、源材质更新、源网格/形变更新时失效、嵌套链接和阴影接收体身份。
- 原生 OpenGL 4.3 测试以两个重叠 Volume 验证 GI intensity=1 的输出与原混合烘焙器逐字节一致，调强度后仍与原混合器一致；Probe 对象和序列化哈希保持，已有直接图和阴影 ID 保持。测试还包括缺失 UV2 自动生成、Dynamic 不改 Mobility、骨骼/Morph 排除、取消、输入变更保护、外部分块来源、撤销重做和按钮布局/重复点击保护。
- 原版 SDK 高光更新缺口在隔离负向测试中复现，修复后 0.05/1/0 均同步到实际图集状态。引擎游戏路径的六组离屏像素对照也证实该系数能影响 Dynamic TiledDeferredGPU 输出，GI 遮蔽会进一步削弱可见差异。
- 本轮没有重跑完整游戏窗口 FPS，也不承诺误差 <=1–5 FPS。Regen 的额外烘焙、I/O 和链接快照工作只在生成/保存/加载时发生；运行时仍使用原 Lightmap shader。SDK 多一个已有系数的同步调用，不新增 GPU 采样。
- Windows/RTX5080 为本次原生覆盖平台。独立测试缺少完整 NetBeans 模块启动环境时可记录服务/Headless 警告；成功标志和检查覆盖见日志。完整打包 SDK 及其他平台仍需用户验证。

持久回归：引擎 `jme3-core/src/test/java/com/jme3/scene/AssetLinkLightmapTest.java`；SDK `tools/tests/LightmapRegenerationSmoke.java` 和 `tools/verify-lightmap-regeneration.ps1`（用户先导出匹配引擎、构建 SDK，使用 JDK25）。忽略的本机证据为 `build/lightmap-regen` 与 `build/specular-mobility-audit`。

本轮与所有其他本地修改一起推送时，使用引擎 `dev_sky_fog_sytem` 和 SDK `master`。最终兼容提交号在两仓库 DEV_HANDOFF.md 的后续检查点记录。
