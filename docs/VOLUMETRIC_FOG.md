# 桌面体积雾

这版以相机视锥内的三维网格计算全局高度雾、局部雾和逐灯散射。SDK 在 **Scene Composer → Volumetric Fog** 管场景开关。默认关闭，已有场景打开时沿用原先的渲染路径。

| 同一相机和灯光 | 图像 |
| --- | --- |
| 关闭。留下原表面照明和物体阴影 | ![离屏测试场景关闭体积雾](volumetric-fog/fog-room-off.png) |
| 开启。梁柱除了在地板上投影，也会遮住背后的雾 | ![离屏测试场景开启体积雾](volumetric-fog/fog-room-on.png) |

以上为引擎在 RTX 5080、OpenGL 4.3、1600×900 下读回的示例画面。两张图使用同一相机。示例中暖色和冷色方向光各有自己的阴影，另有一盏聚光灯。 [示例源码](../jme3-examples/src/main/java/jme3test/light/TestVolumetricFog.java)

## 在 SDK 里做出一束光

1. 在 **Scene Composer → Volumetric Fog** 选中 **Enabled**。先用默认的 **Density 0.02**、**Max Distance 80**。以场景单位为准。相机前 20 单位恒定密度 `0.02` 的雾，透过率约为 `exp(-0.4) ≈ 67%`。
2. 只想让一个房间有雾时，把全局 **Density** 设为 `0`。在 **Spawn** 或 Scene Explorer 的 **Add Spatial** 中添加 **Fog Volume**。节点的平移、旋转、缩放分别控制雾的位置、方向和三个半径。可以把 Box 缩放到房间内部，再用 **Edge Fade** 淡化边缘。Ellipsoid 适合一团低雾。
3. 调整灯的 **Volumetric Scattering Intensity**。默认 `1`，沿用原灯颜色和强度，`0` 只关闭该灯的雾散射。要看到窗框切出的暗带，给对应方向光开启现有的托管阴影，再勾选 **Cast Volumetric Shadow**。每盏灯独立，两个方向光可以同时勾选。
4. 保存 J3O。普通 `SimpleApplication` 加载并挂载场景后，会由场景服务将设置应用到主视口。运行时取消勾选 **Enabled** 即恢复旧渲染。

### 调整体积雾分辨率

在 **Scene Composer → Volumetric Fog** 改下面两个整数，点 **Apply** 预览，再保存 J3O。旧文件沿用自动模式和 48 层。只想撤销分辨率修改时，把这两个值改回 `0`、`48` 即可。**Restore defaults** 会同时重置雾的颜色、密度、开关等其他参数。

| 设置 | 默认值 | 含义 |
| --- | --- | --- |
| Grid pixel size | 0 | 自动时每格最少 12 像素，横向最多 192 格，纵向最多 108 格。指定 1 到 64 时数值越小越细，两轴各不超过 512 格。 |
| Depth slices | 48 | 相机近面到 Max distance 之间分 8 到 128 层，层数越高越能分辨前后遮挡。 |

例如 2560×1440 下，默认网格为 `183×103×48`。设置 `8`、`64` 得到 `320×180×64`，三张 RGBA16F 体积纹理合计约 84 MiB。改为 128 层约为 169 MiB。改变网格会重建纹理并清空旧历史。阴影边界的亮度可能随深度层数变化，过高的分辨率会增加 GPU 耗时和显存占用。

Java 在应用线程调用 `WorldSettings.setVolumetricFogGridPixelSize(8)` 和 `setVolumetricFogGridSizeZ(64)`。运行 `jme3test.light.TestVolumetricFog` 后用 **Q** 切换这组值和默认值。加 `--verify` 做离屏校验，加 `--vulkan` 使用 Vulkan。

| 参数 | 实际作用 |
| --- | --- |
| Density / Height Falloff / Base Height | 基准高度及其下方使用全局基础密度。基准高度以上按指数衰减。 |
| Color | 线性散射反照率。它决定被消光的能量有多少、以什么颜色重新散射。 |
| Anisotropy | `0` 时各方向散射一样。`0.35` 偏向前向散射，朝灯看时通常更容易看出光束。 |
| Max Distance | 相机轴向计算距离。超出此距离保持积分到边界得到的雾；有限的深度层集中在有效距离内。 |

[WorldSettings 启用和默认值](../jme3-core/src/main/java/com/jme3/post/WorldSettings.java#L74) · [FogVolume 属性和序列化](../jme3-core/src/main/java/com/jme3/scene/control/FogVolume.java#L13) · [Light 逐灯属性](../jme3-core/src/main/java/com/jme3/light/Light.java#L431)

## 从一团雾到最终画面

```mermaid
flowchart LR
    W["场景开关"] --> G{"启用且支持计算着色器？"}
    G -->|否| O["原渲染路径"]
    G -->|是| D["全局高度雾 + FogVolume"]
    L["场景灯光及各自的托管阴影"] --> F["逐 froxel 计算消光和散射"]
    D --> F
    H["上一帧的散射结果"] --> F
    F --> I["沿各列积累散射 S 和透射率 T"]
    I --> C["以表面深度读取 S、T"]
    Z["场景深度"] --> C
    C --> R["HDR 颜色 = 原颜色 × T + S"]
```

**体积雾**描述在哪些位置有多少介质。**体积光照**计算光如何在这些介质中被散射和吸收。两者都是独立的概念，可以作为同一条管线的输入和计算阶段。把雾的散射颜色设为黑，雾仍会吸收背景光。把全局密度设为零，只留一团局部雾，灯也能照出一束局部光。介质密度为零时，该区域没有可见的雾中光束。 [Wronski，SIGGRAPH 2014 原始讲义，介质与散射章节](https://bartwronski.com/wp-content/uploads/2014/08/bwronski_volumetric_fog_siggraph2014.pdf#page=6)

### 1. 把视锥切成格子

每个小格叫一个 **froxel**。1600×900 时，默认按约 12×12 屏幕像素一个格，得到 `134 × 75 × 48` 的体积。透视相机按对数分布切层，近处的层比较密，正交相机则按线性距离切层。

以 1600×900 为例，每像素各走 48 步约需 6,912 万个采样位置。共享体积只需约 48.2 万个格子，再在全分辨率按深度插值。两者的每步开销不同，这个比值说明计算位置的数量。两张注入历史纹理和一张积分纹理合计约 11 MiB。 [Java 网格尺寸和派发](../jme3-core/src/main/java/com/jme3/renderer/fog/VolumetricFogRenderer.java#L131) · [GLSL 切片及射线重建](../jme3-core/src/main/resources/Common/MatDefs/VolumetricFog/Froxel.glsllib#L7)

### 2. 在格子里放介质和灯光

光照采样在每个格子内加入固定的空间偏移，再与时序偏移组合，避免整个体积同步跨过阴影边缘而形成明暗脉动。此操作不增加采样次数或纹理访问。历史失效时仍使用格子中心；介质密度始终在中心计算。

CPU 根据局部灯光和 FogVolume 的投影包围范围，为每个 8×8 froxel XY 分块生成候选列表。局部雾索引只在场景结构等变化后重新发现，移动雾体时读取当前变换。GPU 从分块列表读取候选，分别检查灯的距离和圆锥、局部雾的盒体或椭球边界。方向光覆盖视锥，直接遍历参与雾的方向光列表。重叠雾体积累加，空格写入零并跳过灯光。 [打包 FogVolume](../jme3-core/src/main/java/com/jme3/renderer/fog/VolumetricFogRenderer.java#L277) · [XY 分块候选列表](../jme3-core/src/main/java/com/jme3/renderer/fog/VolumetricFogRenderer.java#L360) · [密度计算](../jme3-core/src/main/resources/Common/MatDefs/VolumetricFog/Injection.comp#L89) · [逐灯散射](../jme3-core/src/main/resources/Common/MatDefs/VolumetricFog/Injection.comp#L116)

体积阴影复用这盏灯的几何阴影图。方向光先选自己的级联，点光选自己的立方体面，聚光灯用自己的投影矩阵。把 froxel 投到该图，比较它和遮挡物到灯的深度。墙在前面时，格子少得到这盏灯的光，其他灯照常参与。图集覆盖范围、阴影距离及阴影预算决定哪些位置有可用遮挡，缺图时该灯按无遮挡散射。雾自身遮住更多雾需要沿朝向光源的路径再算介质透射，这版只将**几何遮挡**用于逐灯阴影。 [阴影图集和逐灯记录](../jme3-core/src/main/java/com/jme3/shadow/ShadowManager.java#L847) · [froxel 深度比较](../jme3-core/src/main/resources/Common/MatDefs/VolumetricFog/Injection.comp#L34)

阴影每格每灯仍只做一次深度比较。存在局部灯或体积阴影时，在格内轻微抖动光照采样，再将格中心用世界位置投到上一帧体积。散射历史的最大权重为 90%。密度变化、光照变化和超出历史视锥会降低或拒绝历史权重。密度始终在格中心取样。 [GLSL 重投影](../jme3-core/src/main/resources/Common/MatDefs/VolumetricFog/Injection.comp#L157) · [Java 历史与抖动开关](../jme3-core/src/main/java/com/jme3/renderer/fog/VolumetricFogRenderer.java#L240)

启用方向光体积阴影时，积分阶段从当前三维散射纹理读取两个对称位置，逐层交替对角方向，在密度边界减弱滤波。它保留本格消光值，不额外读取阴影图。静止时，相邻帧的阴影采样可能恰好落在遮挡物两侧，即使某格的重投影因此被拒绝，仍可沿相同视线混合 90% 的上帧积分散射。只读写当前线程负责的格子，复用已有积分纹理。真正移动相机、改变灯光或重建雾网格后会跳过这一步。TAA 的亚像素抖动不计作相机移动。移动遮挡物可能短暂保留历史。

### 3. 沿射线积分，再按深度合成

想象沿摄像机射线把雾分成若干薄片。每片的透射率是 `exp(-消光系数 × 薄片厚度)`。远处薄片散射出的光还要穿过前面的薄片，所以每列从近到远累计两样东西，能来到镜头的散射光 `S`，以及背景还能穿过的比例 `T`。积分保存在一张三维 RGBA16F 纹理，RGB 是 `S`，A 是 `T`。

墙面很近时，只取墙前的积分。看向背景时，取到雾的计算距离。HDR 合成直接使用 `原颜色 × T + S`，关闭深度写入并保留场景原 alpha。标准透明 PBR、SinglePass Phong 和 Unshaded 按透明片元自己的深度读取同一份结果；加法混合表面只衰减自身光。 [积分计算](../jme3-core/src/main/resources/Common/MatDefs/VolumetricFog/Integration.comp#L7) · [深度取样和插值](../jme3-core/src/main/resources/Common/ShaderLib/FogVolumeSampling.glsllib#L4) · [透明材质采样](../jme3-core/src/main/resources/Common/ShaderLib/TransparentVolumetricFog.glsllib)

## 关闭时的渲染路径

主视口只有选中了启用的场景设置，且渲染器具备 OpenGL 4.3、SSBO 和半浮点目标能力，才走体积路径。关闭时不存在雾的计算、深度解析、目标重定向、纹理绑定或透明 shader 变体。FogVolume 仍能随场景保存。主视口与场景输出纹理兼容时，开启雾也只需借用同一颜色附件，用现有深度读取，不复制场景颜色。MSAA 或深度 renderbuffer 要额外解析深度。 [FrameGraph 条件](../jme3-core/src/main/java/com/jme3/renderer/RenderManager.java#L2102) · [主视口挂接](../jme3-core/src/main/java/com/jme3/renderer/RenderManager.java#L2268) · [目标和解析策略](../jme3-core/src/main/java/com/jme3/renderer/VolumetricFogOutput.java#L49) · [透明变体选择](../jme3-core/src/main/java/com/jme3/material/Technique.java#L217)

这一版覆盖主视口的直接体积散射、Box 与 Ellipsoid 介质和逐灯几何阴影。进一步扩展可以覆盖 GI 探针注入、多次散射、介质自阴影、可编写的 Volume Material、MultiPass Phong 和自定义透明 shader。默认窗口直接 MSAA 且没有可用的场景输出目标时会回退，带独立输出目标的 4× MSAA 已验证。

## 本机验证

| 对照 | RTX 5080，OpenGL 4.3 离屏结果 |
| --- | --- |
| 同一进程关闭 → 开启 → 关闭 | Forward、Deferred、TiledDeferredCPU、TiledDeferredGPU 的颜色读回逐字节一致。RGBA16F 纹理输出也逐字节一致。 |
| 与改动前分开启动，双方都关闭 | GPU 中位数均约 0.208–0.209 ms。CPU 提交波动重叠。不同 JVM 的 8 位图像存在极少量低位波动，改动前两个独立进程之间也可复现。 |
| 开启雾，1600×900 Forward | 纹理输出的 GPU 中位数增加 0.052–0.053 ms，CPU 提交增加约 0.08–0.16 ms。需要重定向的默认输出中，GPU 增加 0.081–0.083 ms，CPU 提交增加约 0.87–1.31 ms。测试为两盏方向光、一盏聚光灯和两个局部雾体积。 |
| 透明物体深度采样 | Unshaded、SinglePass Phong、PBR 在单采样纹理输出及 4× MSAA 输出通过。 |

以上为主视口离屏采样。CPU 提交与 GPU 尾延迟的波动大于 GPU 中位数差值。实际游戏性能对照应继续遵循 P0 基线，分别记录 CPU 提交、GPU 工作和 Windows HDR/SDR 呈现开销。 [引擎帧率基线](../RENDERING_QUALITY_ROADMAP.md#p0最高优先级引擎帧率基线与-windows-呈现开销)

## 实现资料怎么选

| 资料 | 可以直接对应到本项目的部分 |
| --- | --- |
| Wronski, SIGGRAPH 2014 | 视锥体积、光照和积分拆分、缓存和重用方式。适合先读原理。 [原始讲义](https://bartwronski.com/wp-content/uploads/2014/08/bwronski_volumetric_fog_siggraph2014.pdf) |
| Hillaire, SIGGRAPH 2015, Frostbite | 更完整的介质建模、粒子体素化和介质自阴影。适合参考下一层能力。 [原始课件入口](https://advances.realtimerendering.com/s2015/index.html) |
| UE4.27 | 相机视锥体积、时间重投影、Volume 材质、按灯散射强度与阴影。其版本文档列出单方向光 CSM，本实现为每盏灯查询各自的托管记录。 [UE4.27 官方说明](https://dev.epicgames.com/documentation/unreal-engine/volumetric-fog?application_version=4.27) |
| Godot 4 Forward+ | 实现结构最接近。Compute 注入、方向光独立采样、分簇筛选局部灯、时域稳定和积分。本版使用 JME 自己的 tile 列表与阴影图集。 [FogVolume 设计](https://godotengine.org/article/fog-volumes-arrive-in-godot-4/) · [原始 GLSL](https://github.com/godotengine/godot/blob/master/servers/rendering/renderer_rd/shaders/environment/volumetric_fog_process.glsl) |
| Three.js / WebGL | `three-good-godrays` 沿可见像素的视线步进并查询阴影，适合对照单个或少量光束。Three.js 官方时域体积光示例属于 WebGPU 路径。 [WebGL 项目源码](https://github.com/Ameobea/three-good-godrays) · [Three.js WebGPU 示例](https://threejs.org/examples/webgpu_volume_lighting_traa.html) |
| OpenGL / Unity 示例 | OpenGL 项目可对照三维网格 compute 的组织。Unity ADAM 示例可对照场景中光源、雾和艺术参数的配合。 [OpenGL VolumeFog](https://github.com/wyzwzz/VolumeFog) · [Unity ADAM 源码](https://github.com/Unity-Technologies/VolumetricLighting) |

## 复现

```powershell
.\gradlew.bat :jme3-examples:runExamples -Pexample=jme3test.light.TestVolumetricFog
.\gradlew.bat :jme3-examples:runExamples -Pexample=jme3test.light.TestVolumetricFog --args=--verify
```

交互模式用 `F` 开关体积雾，`G` 切换全局雾，`1/2/3` 切换三盏灯的体积阴影，`R` 切换渲染路径。
