## 2026-12-30 · PointShadow240 后续优化（待开发）

引擎 `dev_feature_lightmap_baker` 的 `a2b9aaf74` 已支持四面体投影、Depth16 和跨灯 MDI。下面四项仍待实现，按优先级排列。SDK `master` 的 `6d46ae22` 解决了编辑器运动路径标记的开销，场景里的 240 个可见 PBR 灯球仍需独立处理。

### 开发顺序

1. [ ] **减少 Tiled Deferred 下逐 Geometry 的光源排序。** 从 [Geometry.updateWorldTransforms / updateWorldLightList](jme3-core/src/main/java/com/jme3/scene/Geometry.java#L591) 和 [LightList.sort](jme3-core/src/main/java/com/jme3/light/LightList.java#L205) 查起。评估延迟到真正依赖顺序的调用方再排序，保留 Forward、透明物体和依赖距离顺序的探针选择。覆盖同一物体被多个视口、不同渲染路径使用及运行时切换的情况。
2. [ ] **减少 GBufferPass 中的重复光源过滤。** 追踪 `DefaultLightFilter.filterLights()`，区分写入 GBuffer 时需要的探针及材质输入与延迟光照阶段处理的局部灯。验证材质回退、光源作用范围、探针混合和阴影索引。
3. [ ] **分离灯光运动与灯球可视化。** 用轻量节点驱动 `MotionEvent` 和 `LightControl`，按共享网格和兼容材质批量实例化绘制可见灯球。保留位置、颜色、发光、可见性及投影行为。验收时要恢复可见灯球，并比对开启 GI 和后处理时的亮度。
4. [ ] **保留现有 TileBasedShadowMap，分阶段测量 GPU。** 分别记录图集准备、投影物剔除、间接命令生成、深度绘制和光照采样。记录入图灯数、投影面数、图集尺寸、跨灯 MDI 和回退原因。按 [Windows P0 基线](RENDERING_QUALITY_ROADMAP.md) 分开测 CPU 提交、GPU 执行和窗口呈现。

### 已验证的诊断基线

本机 SDK `build/point240-analyze-261230-1125/report/index.html` 及同目录 CSV 仅供本机查阅。使用 TestAndroidProject 的 `Scenes/PointShadow240.j3o`（SHA-256 前缀 `E3F99068D81C`），固定全景相机，Vulkan 离屏 1172×645，GPUScene、TiledDeferredGPU、TileBasedShadowMap 开启。文件保存 60 盏投影灯，测试进程将 240 盏全部开启，保留运动路径。每组独立进程，预热 1,000 帧，计时 #1000–1299，GPU 查询 #1303–1310，运动截图 #1317–1322，暂停截图 #1323–1325。全部计时帧均为 960 面、跨灯 MDI。

| 同一引擎的场景副本 | 运行 ID | FPS | 渲染线程耗时中位数（ms） | GPU 区间中位数（ms） |
| --- | --- | ---: | ---: | ---: |
| 原场景 | fullVk01 / fullVk2 | 85.51 / 81.26 | 11.41 / 11.98 | 6.78 / 6.69 |
| 移除 WorldSettings，隐藏灯球但保留网格更新 | bareculledVk1 | 77.82 | 12.52 | 5.12 |
| 移除 WorldSettings，空节点驱动灯光 | barenodesVk1 | 134.61 | 7.11 | 5.20 |

后两组的九帧对照中，RGB8 最大通道差超过 2 级的像素为 16 / 6,803,460。保留 WorldSettings 时，隐藏灯球与空节点的两轮对照分别有 2,078,408 和 2,033,355 个位置超差，亮度差异尚未解释。空节点结果只用于定位更新成本，不能作为可见灯球的最终帧率。

独立 `profileVk` 的 JFR 中，首次采到截图调用之前 4 秒内，Vulkan 主线程 364 个样本有 145 个同时落在 `LightControl.spatialToLight` 与 `LightList.sort`，122 个落在 `GBufferPass.execute`，其中 43 个包含 `DefaultLightFilter.filterLights`。样本占比无法直接换算成每帧耗时。渲染线程计时包含场景更新和等待，GPU 查询覆盖整段渲染。尚未测纯提交和窗口呈现，上一轮 `point240-cast-261230/wide240-vkB` 的 60.82 FPS 波动原因未完全确定。

## 早期讨论存档（六面投影版本）

你怀疑的方向是对的，目前 JME 的阴影分辨率分配策略确实存在优化空间，而且性能影响非常大。

我刚刚实际跑了一轮对照测试。
一、测试场景的点光源是无限半径吗？
不是。直接读取 PointShadow240.j3o 确认了以下配置。
参数	实际值
动态点光源	240
光源半径	6.4
阴影分辨率上限	128
PCF Radius	1
投影面数量	1,440
GPU 跨灯批量绘制	已启用
二、降低阴影分辨率后的实际性能
RTX 5060 Ti，Vulkan，TiledDeferredGPU，960×540，独立 Java 进程，预热 1,000 帧，240 盏灯全部动态投影。
指标	每面 128	每面 64
图集尺寸	4864²	2432²
图集显存	90.25 MiB	22.56 MiB
GPU 渲染耗时	22.72 ms	7.47 ms
FPS 中位数	42.4	116.4
FPS 波动范围	42.0～42.5	115.2～116.6
性能提升约 2.75 倍。

画面方面，8 对同帧截图中，约 1.11% 的像素存在超过 2 级的 RGB 通道差异，主要集中在阴影边缘。

[查看可拖动的画面对比、差异图和性能报告](D:/MyWorks/Jme3/Sources/jmonkeyengine/build/shadow-lod-check-1798527756810/index.html)

本次是离屏测试，GPU 时间包含其他渲染阶段，尚未单独测量纯 CPU 提交和 Windows 窗口呈现开销。
三、JME 当前到底有没有动态计算分辨率？
有，但存在一个关键问题。

当前代码在 [TiledShadowAtlas.java 第 55 行 (line 55)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/java/com/jme3/shadow/TiledShadowAtlas.java#L55)。

它根据光源半径、相机距离、FOV 和屏幕分辨率估算光源的屏幕投影直径。

我实际回放了 720 帧动画，得到以下结果。
窗口分辨率	光源投影直径	128 档灯数	64 档灯数
960×540	77.53～150.36 px	240	0
1280×720	103.37～200.49 px	240	0
动态分辨率逻辑虽然存在，但这个场景里所有灯始终使用最高分辨率。

当前从 128 降到 64 的触发条件是投影直径不超过 56 像素。
四、与原始 TileBasedShadows 的关键区别
我又核对了你本地的 C++ 原工程。
技术	原始 TileBasedShadows	当前 JME
点光源投影	四面体投影	立方体六面投影
每灯占用	1 个 Tile	6 个 Tile
动态分辨率	支持	支持
图集管理	四叉树	按尺寸排序排列
深度格式	Depth16	Depth32F
GPU 剔除	Mesh × Light	Mesh × Face
原版的关键代码在 [PointLight.cpp 第 136 行 (line 136)](D:/MyDowns/TileBasedShadows/TileBasedShadows/src/PointLight.cpp#L136)。

它根据屏幕投影大小分配一个 Tile，然后将四面体的四个投影面塞进这个 Tile。

假设两边都申请 128 的分辨率。
原始工程
┌───────────┐
│ \       / │
│   \   /   │
│     X     │  128 × 128
│   /   \   │
│ /       \ │
└───────────┘

当前 JME
┌─────┬─────┬─────┐
│ +X  │ -X  │ +Y  │
├─────┼─────┼─────┤
│ -Y  │ +Z  │ -Z  │
└─────┴─────┴─────┘
每个面都是 128 × 128
相同标称分辨率下，JME 分配的深度纹素数量是原版的 6 倍，加上深度格式差异，理论存储量达到 12 倍。两种投影的实际画质也不同。

这也是之前实现与原版存在的重要差距。
五、原版也会预分配绘制缓冲区吗？
会。我读取了原版的 sponza.mesh，其中有 103 个子网格。

原版在 [TiledDeferred.cpp 第 261 行 (line 261)](D:/MyDowns/TileBasedShadows/TileBasedShadows/src/TiledDeferred.cpp#L261) 预分配绘制命令和灯索引缓冲区。
103 × 256 × (20 + 4) 字节
≈ 0.604 MiB
当前 JME 测试场景的可见实例缓冲区为：
188 × 240 × 6 × 64 字节
≈ 16.52 MiB
原版主要保存灯的索引，JME 为每个潜在投影面预留了完整矩阵空间。
六、我建议下一步优化
按优先级排列：
1. 重新设计动态阴影分辨率计算，将整盏灯的屏幕覆盖面积转换为每个投影面真正需要的分辨率。
2. 支持 32、64、128、256、512 多级分辨率。
3. 实现原版四面体阴影投影，减少每盏灯占用的图集面积。
4. 支持 Depth16 阴影图集。
5. 将 GPU 可见实例记录改为紧凑索引，减少矩阵重复存储。
6. 改进 GPU 剔除并行度，参考原版的 Mesh × Light 工作组设计。
我认为应该优先修复第 1 项。 这次实测已经证明，当前分辨率策略对这个场景的性能影响非常大。比起直接把全部灯固定为 64，更合理的是让远处的小灯自动降档，近处的重要光源保留高质量阴影。

这次只做了源码分析和独立进程验证，没有修改引擎、SDK 或项目资产。

分辨率都128x128？还是说这个128x128不是tile尺寸？
128×128 指的是一个 Tile 的尺寸。 上一张示意图是假设两边都申请 128×128 的 Tile，方便比较。
原始 TileBasedShadows
一盏点光源占用 1 个 Tile，内部容纳四个三角形投影面。
       128
   ┌─────────┐
   │\   A   /│
   │  \   /  │
128│ B  X  C │
   │  /   \  │
   │/   D   \│
   └─────────┘
当前 JME
一盏点光源占用 6 个 Tile，每个 Tile 都是独立的 128×128。
      128     128     128
   ┌───────┬───────┬───────┐
128│  +X   │  -X   │  +Y   │
   ├───────┼───────┼───────┤
128│  -Y   │  +Z   │  -Z   │
   └───────┴───────┴───────┘
实际分配情况
项目	原始工程	当前 JME 测试场景
Tile 最小尺寸	64	64
Tile 最大尺寸	512	128（灯光配置）
每盏灯占用 Tile 数	1	6
是否动态计算	是	是
实际 Tile 尺寸	随屏幕覆盖变化	当前视角全部为 128
整张 Atlas 尺寸	8192×8192	4864×4864
你截图中原始工程左下角那些大小不一的小方块，每一个就是一盏点光源的 Tile。

所以目前 JME 虽然实现了分块阴影图集，但还没有实现原始工程的四面体投影技术。这一点对图集利用率有很大影响。

1 条注释六、我建议下一步优化 按优先级排列： 重新设计动态阴影分辨率计算，将整盏灯的屏幕覆盖面积转换为每个投影面真正需要的分辨率。 支持 32、64、128、256、…
实现这些的话，需要改动哪些代码？
用时 1分钟 12秒
我核对了当前 dev_feature_tb_shadow_map 分支的源码。这六项优化可以主要限制在 jme3-core 的阴影模块和相关 Shader 中，不需要大规模重构渲染管线。 注释 1

其中改动最大的是四面体投影，其次是 GPU 剔除和实例数据压缩。
一、整体修改范围
模块	是否修改	改动程度
jme3-core/shadow	✅	较大
jme3-core/renderer/gpuscene	✅	局部
Common/MatDefs/Shadow/Tiled	✅	较大
Common/ShaderLib/ManagedShadows	✅	局部
VolumetricFog	✅	少量采样逻辑
jme3-examples	✅	测试
VulkanDrv	❌	采用兼容方案
jme3-lwjgl3	❌	无需修改
jme3-lwjgl	❌	无需修改
RayFlux GI	❌	无需修改
PBRLighting.j3md	❌	无需修改
PBRLighting.frag	❌	无需修改
FrameGraph	❌	复用现有 Pass
SDK	❌	沿用现有开关
二、六项优化分别修改哪些代码
1. 重新设计动态分辨率计算
改动程度较小，建议优先实施。

主要修改 [TiledShadowAtlas.java (line 55)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/java/com/jme3/shadow/TiledShadowAtlas.java#L55)。

涉及的方法：
resolution()
requestedSize()
fit()
pack()
当前实现直接将整个光源的屏幕投影直径用于每一个立方体面。

建议调整为：
光源屏幕覆盖范围
        ↓
估算实际需要的阴影纹素数量
        ↓
根据投影方式分配分辨率
        ↓
分辨率分级 + 滞回
        ↓
Atlas 分配
同时优化图集尺寸稳定性，避免灯光移动时频繁销毁、重新创建深度纹理。
2. 支持更多分辨率等级
主要修改同一个 TiledShadowAtlas.java。

目前已经支持分辨率逐级减半，但最低限制为 64。

建议支持：
等级	Tile 分辨率
极低	32×32
低	64×64
中	128×128
高	256×256
极高	512×512
[LightShadowSettings.java (line 53)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/java/com/jme3/shadow/LightShadowSettings.java#L53) 可以保持原样，用户配置继续作为分辨率上限，32 仅作为内部自动降级档位。

这样也不用修改 SDK 属性面板和 J3O 序列化。
3. 实现原版四面体阴影投影
这是改动最大的一项。

建议新增独立的四面体投影实现，保留现有立方体实现。
新增文件
jme3-core
├── shadow
│   └── TetrahedralShadowProjection.java
│
└── Common
    └── ShaderLib
        └── TetrahedralShadow.glsllib
分别负责四面体投影矩阵、朝向、裁剪平面，以及 Shader 的选面和 UV 映射。
修改文件
文件	修改内容
[ShadowManager.java (line 951)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/java/com/jme3/shadow/ShadowManager.java#L951)	投影方式选择、阴影记录生成
[TiledShadowAtlas.java (line 26)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/java/com/jme3/shadow/TiledShadowAtlas.java#L26)	每盏点光分配一个 Tile，保存四套投影矩阵
[Depth.vert](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/resources/Common/MatDefs/Shadow/Tiled/Depth.vert)	四面体顶点投影
[Depth.frag](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/resources/Common/MatDefs/Shadow/Tiled/Depth.frag)	三角形区域裁剪，防止跨面写入
[Depth.j3md](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/resources/Common/MatDefs/Shadow/Tiled/Depth.j3md)	增加材质参数和宏
[ManagedShadows.glsllib (line 89)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/resources/Common/ShaderLib/ManagedShadows.glsllib#L89)	四面体选面、采样、PCF 边界处理
[Injection.comp (line 60)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/resources/Common/MatDefs/VolumetricFog/Injection.comp#L60)	同步体积雾阴影采样
[TiledShadowDebug.java (line 148)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/java/com/jme3/shadow/TiledShadowDebug.java#L148)	四面体图集可视化
当前 ShadowRecord 每盏灯已经预留了六套矩阵，完全可以容纳四面体的四套矩阵。

可以复用现有未使用的 Record[33].w 标记投影类型，不增加纹理槽位。
是否需要修改 VulkanDrv？
原始工程使用了 Geometry Shader 和 gl_ClipDistance。

参考 [tiledShadowMapPoint.gsh (line 40)](D:/MyDowns/TileBasedShadows/Data/shaders/GLSL/tiledShadowMapPoint.gsh#L40)。

我核对了当前 VulkanDrv，它支持 Geometry Shader，但设备创建时没有启用 shaderClipDistance。

因此建议采用：
Compute Shader 生成可见投影面
             ↓
MultiDrawIndirect
             ↓
Vertex Shader 四面体投影
             ↓
Fragment Shader 三角区域裁剪
这样可以避免修改 VulkanDrv。不过片元裁剪的实际性能需要验证。
4. 支持 Depth16
改动程度较小。

修改两个文件即可覆盖主要逻辑。
- [TiledShadowAtlas.java 第 150 行 (line 150)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/java/com/jme3/shadow/TiledShadowAtlas.java#L150)
- [ShadowManager.java 第 997 行 (line 997)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/java/com/jme3/shadow/ShadowManager.java#L997)
当前：
depth = new Texture2D(width, height, Image.Format.Depth32F);
可以根据设备能力选择：
Image.Format.Depth16
同时调整图集显存预算、格式能力判断和资源重建条件。

现有两个后端已经有对应格式支持：
- [VulkanDrv.java 第 3004 行 (line 3004)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-vulkan/src/main/java/com/jme3/renderer/vulkan/VulkanDrv.java#L3004)
- [GLImageFormats.java 第 318 行 (line 318)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/java/com/jme3/renderer/opengl/GLImageFormats.java#L318)
需要重点验证深度精度、阴影痤疮和 Bias。
5. 将 GPU 可见实例记录改为紧凑索引
当前每个可见实例保存完整的矩阵。
mat4 visible[];
每条记录占用 64 字节。

建议改为：
struct ShadowInstance {
    uint meshIndex;
    uint faceIndex;
};
每条记录只需要 8 字节，矩阵从共享的投影物体数据中读取。

涉及文件：
文件	修改内容
[TiledShadowBatch.java (line 40)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/java/com/jme3/renderer/gpuscene/TiledShadowBatch.java#L40)	缓冲区容量、数据绑定
[ShadowCasterBatch.java (line 373)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/java/com/jme3/renderer/gpuscene/ShadowCasterBatch.java#L373)	32 MiB 预算计算
[GpuSceneGeometry.java (line 53)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/java/com/jme3/renderer/gpuscene/GpuSceneGeometry.java#L53)	支持阴影专用实例顶点布局
Cull.comp	输出紧凑索引
Depth.vert	根据索引读取矩阵
Depth.j3md	增加对应 SSBO 声明
这里需要注意，当前 GpuSceneGeometry 将实例属性固定为 16 个 Float。建议给阴影增加专用布局入口，普通 GPUScene 继续使用原来的矩阵布局。

以之前 548 个投影网格、240 盏点光为例：
数据结构	理论预留空间
当前 64 字节 × 6 面	48.16 MiB
紧凑 8 字节 × 6 面	6.02 MiB
紧凑 8 字节 × 4 面	4.01 MiB
这样连原先的 32 MiB 限制都可以保留。
6. 改进 GPU 剔除并行度
主要修改：
- [Cull.comp](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/resources/Common/MatDefs/Shadow/Tiled/Cull.comp)
- [Cull.j3md](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/resources/Common/MatDefs/Shadow/Tiled/Cull.j3md)
- [TiledShadowBatch.java (line 61)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/java/com/jme3/renderer/gpuscene/TiledShadowBatch.java#L61)
当前 JME 的实现：
一个 GPU 线程负责一个 Mesh
    └── 循环遍历 1440 个阴影面
当前测试场景只有 188 个投影网格，实际只派发了三个工作组，每组 64 个线程。

原版 [drawListGen.csh (line 38)](D:/MyDowns/TileBasedShadows/Data/shaders/GLSL/drawListGen.csh#L38) 的实现：
一个 GPU 工作组负责一个 Mesh
    ├── Thread 0   → Light 0
    ├── Thread 1   → Light 1
    ├── Thread 2   → Light 2
    └── Thread 255 → Light 255
建议参考原版进行改造，先做光源球体与 Mesh AABB 相交测试，通过后再进行投影面剔除。

这一项独立于四面体投影，可以提前实施。
三、最终建议的架构
ShadowManager
    │
    ├── DirectionalLight
    │       └── 原有 CSM
    │
    ├── Traditional Shadows
    │       └── 原有阴影逻辑
    │
    └── TileBasedShadows
            │
            ├── Dynamic Resolution
            ├── Depth16 / Depth32F
            ├── GPU Mesh × Light Culling
            ├── Compact Shadow Instances
            │
            ├── PointLight
            │     ├── Tetrahedral Projection
            │     └── Cube Projection（兼容回退）
            │
            ├── SpotLight
            │     └── Perspective Projection
            │
            └── Local Shadow Atlas
                      │
               ManagedShadows.glsllib
                      │
              Forward / Deferred
带骨骼动画、Alpha Test、特殊 LOD 等暂时无法进入批量绘制的对象，第一版可以保留现有六面投影兼容路径。回退时必须同步选择对应的图集布局和采样方式。
四、建议开发顺序
阶段	开发内容	复杂度
第一阶段	动态分辨率优化、32 档位、Depth16	低
第二阶段	GPU 并行剔除、紧凑实例索引	中
第三阶段	四面体投影、裁剪、PCF 接缝处理	高
第四阶段	调试图集、兼容性和性能回归	中
生产代码预计涉及 10～13 个现有文件，新增约 2～4 个文件，主要集中在 jme3-core。

我建议先完成前两个阶段，再独立开发四面体投影。之前实测仅降低分辨率就从 42.4 FPS 提升到了 116.4 FPS，值得先解决分辨率分配问题。

以上是基于当前源码的改动评估，尚未修改代码。

为啥不需要改动pbr相关就可以获得改动后的阴影采样效果？
因为当前 JME 的 PBR 光照计算与阴影采样已经解耦了。

PBR 材质通过公共 Shader 库获取阴影可见度，不需要知道底层使用哪种阴影技术。
1. 当前 PBR 的阴影调用方式
查看 [PBRLighting.frag 第 7 行 (line 7)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/resources/Common/MatDefs/Light/PBRLighting.frag#L7)，已经引入了公共阴影库。
#import "Common/ShaderLib/ManagedShadows.glsllib"
在第 144 行进行光照计算时：
lightData0.rgb *= managedShadow(
    shadowIndex,
    wpos,
    surface.normal,
    g_ShadowReceive
);
managedShadow() 返回阴影可见度。
- 1.0 完全受光
- 0.5 部分遮挡
- 0.0 完全遮挡
PBR 只需要将光源贡献乘以这个结果。
2. 真正需要修改的是公共阴影库
[ManagedShadows.glsllib (line 65)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/resources/Common/ShaderLib/ManagedShadows.glsllib#L65)

改造后的调用关系如下：
PBRLighting.frag
        │
        ▼
  managedShadow()
        │
        ├── DirectionalLight
        │       └── CSM 采样
        │
        ├── Traditional PointLight
        │       └── Cube 六面采样
        │
        ├── Tiled PointLight
        │       └── 四面体采样（新增）
        │
        └── Tiled SpotLight
                └── Atlas 采样
        │
        ▼
  Shadow Visibility
        │
        ▼
   PBR 光照计算
只要保持 managedShadow() 的函数接口不变，内部就可以更换阴影算法。
3. 哪些材质可以自动受益？
目前已经复用该公共阴影库的包括：
Shader	是否需要修改自身源码
PBRLighting.frag	不需要
Lighting.frag	不需要
SPLighting.frag	不需要
PreintegratedSkin.frag	不需要
Deferred/LightList.glsllib	不需要
Deferred/PbrModel.glsllib	不需要
VolumetricFog/Injection.comp	需要，它有独立的阴影采样逻辑
4. 为什么也不需要增加纹理槽位？
因为当前已经具备：
uniform sampler2D g_ShadowAtlas;
uniform sampler2D g_ShadowRecords;
uniform sampler2D g_TiledShadowAtlas;
四面体投影仍然写入现有的 g_TiledShadowAtlas，投影矩阵和类型信息仍然通过 g_ShadowRecords 传递。

因此可以保持现有资源绑定接口。

需要注意，PBR Shader 最终仍然需要重新编译，因为它引入的公共 Shader 库发生了变化，但 PBRLighting.j3md 和 PBRLighting.frag 本身无需编辑。

这就是公共阴影采样接口的价值，以后继续引入其他阴影算法，也可以尽量限制在阴影模块内部。

1 条注释jme3-core/renderer/gpuscene ✅ 局部
这个改动会影响到主视口gpuScene渲染？
用时 11秒
可以做到不影响主视口 GPUScene 的渲染逻辑。 注释 1

我刚核对了源码，当前两者的关系如下：
主视口 GPUScene                  阴影 GPUScene
       │                              │
GpuScenePipeline               ShadowCasterBatch
       │                              │
主视口剔除                        TiledShadowBatch
       │                              │
独立 Visible Buffer             独立 Visible Buffer
独立 Commands Buffer            独立 Commands Buffer
       │                              │
       └──────────────┬───────────────┘
                      │
              GpuSceneGeometry
                      │
              MultiDrawIndirect
两者拥有独立的剔除逻辑和缓冲区，但复用了底层绘制类。
具体影响范围
文件	是否修改	主视口影响
GpuScenePipeline.java	❌	无
FastVisibility.java	❌	无
ShadowCasterBatch.java	✅	仅修改分块阴影入口
TiledShadowBatch.java	✅	阴影专用
Shadow/Tiled/Cull.comp	✅	阴影专用
GpuSceneGeometry.java	⚠️	需要隔离处理
唯一需要特别注意的地方
[GpuSceneGeometry.java 第 60 行 (line 60)](D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/java/com/jme3/renderer/gpuscene/GpuSceneGeometry.java#L60) 目前固定使用 16 个 Float 作为实例数据，也就是一个 mat4。

如果直接将其改为紧凑索引，就会影响主视口。

我的建议是保留原有构造方法和数据布局，新增一个仅供阴影使用的构造入口。
GpuSceneGeometry
    ├── 原有实例布局
    │     ├── mat4 InstanceData
    │     ├── mat4 PreviousInstanceData
    │     └── 主视口、Velocity、TAA
    │
    └── 新增阴影实例布局
          ├── MeshIndex
          ├── FaceIndex
          └── TiledShadowBatch 专用
这样主视口的以下功能都可以保持原有实现：
- GPU Frustum Culling
- Hi-Z Occlusion Culling
- GPU LOD
- GPU Scene 实例合并
- GBufferPass Velocity
- TAA 历史变换
- RayFlux GI
我会建议将修改边界限定为阴影专用代码，以及 GpuSceneGeometry 的增量扩展，禁止修改主视口现有的数据布局和执行逻辑。

当然，最终仍需要通过 OpenGL、Vulkan 的画面一致性和性能回归测试确认。当前只是源码评估，尚未修改。
