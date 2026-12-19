# SDFGI 动态漫反射

在桌面 Forward、Deferred、TiledDeferredCPU 或 TiledDeferredGPU 视口中，用模型 SDF 和表面缓存或 GPU 近场网格计算动态间接光。默认关闭。需要 `jme3-plugins`、计算着色器、SSBO、RGBA16F 和至少 16 个片元纹理单元。示例用 OpenGL 4.3 或 Vulkan。没有新增 JNI、VulkanDrv 或硬件光追要求。

## 使用

1. 在 SDK 模型转换时同时烘焙 **Bake SDF** 和 **Bake surface attributes**，将生成的 J3O 放入场景。刚体可复用同一烘焙根并更新根变换。修改网格、内部子节点布局或材质后要重新烘焙。
2. Java SE 项目属性中进入 **Render → SDFGI**，勾选 **Enable SDFGI** 并应用。游戏下次启动读取资产根目录的 `Render/project.properties`。也可在原文件中加入下列键，保留原有其他渲染设置。
3. 在 3DViewer 选 Lit，使用 Forward 或延迟渲染，通过 **Visualize → SDFGI** 对照预览、冻结和重置。选 **Use scene / project settings** 恢复项目与场景合并后的设置。已应用的静态光照图、动态物体的烘焙探针会优先工作。单独检查 SDFGI 时可暂停 Apply baked GI。
4. 保留服务文件 `META-INF/services/com.jme3.app.state.ProjectAppStateProvider`。合并 JAR 时要合并所有服务提供者，包括 VT。项目启用时，SimpleApplication 在 `simpleInitApp()` 前挂载 SDFGIAppState。仅场景启用时，选中该 WorldSettings 后才会挂载，卸载场景后移除。

### 间距、遮挡和反弹

- **8 cells per probe** 对应 `sdfgi.linkProbeSpacing`，默认关闭。在项目或场景面板勾选后，**Finest cell size** 仍可编辑。填 0 时按 0.125 计算，填 0.25 时水平探针间距为 2，填 0.5 时为 4。**Probe spacing** 只读，**Fine cascade coverage** 和 **GI range** 暂停编辑。共享体素化采用另一种固定比例，联动期间暂停。取消联动并应用，恢复保存的手动值和共享请求。联动固定最细层的比例，级联随相机移动，同一层内没有按房间改变密度。
- 手动模式下，设置 **Fine cascade coverage** 会更新水平间距和最细格长。半径 32 对应间距 4，128 格独立 GPU 网格的格长为 0.5，三级的 **GI range** 为 256。两个距离按钮均会改动这组参数。
- **Enable occlusion** 默认开启。关闭后反弹光跳过探针到表面的可见性权重，并沿表面扩大插值范围。这样能缓解网格点正好压在单个暗探针上时出现的黑带。探针朝向、真实射线相交和天空遮挡仍然生效，背光处仍有明暗变化。薄墙两侧可能串光，重新勾选可恢复默认的可见性筛选。**Voxel visibility** 选择体素或距离矩估计，关掉反弹光遮挡后的调试图不能代替天空可见率。
- **Bounces** 默认 0，自动估计至多两次命中，第二段最多 16 步。1 只计算首次命中。2 到 4 使用完整的每段预算，最细级在同一次更新中平均两条互补的余弦加权路径，其他级保持一条。每次反弹都会乘材质漫反射率与 **Secondary bounce strength**，强度为 0 时跳过后续反弹。全封闭且没有光源的区域不会因此发光。
- 关闭平行光也可以检验天光。开启 EnvironmentLight 和 Diffuse enabled，等待天空贴图就绪，保持相机和曝光不变，对比环境强度 0、0.25 和 0.5。**Include environment light** 控制命中表面的天空反弹，接收点的直接天光按自己的天空可见率计算。窄开口按天空方向修正颜色，保留表面法线方向的亮度。**Intensity** 默认 1，在覆盖区内对反弹光和可见的漫反射天光统一乘一次，边缘渐变到普通环境光。旧场景设为 3 时，漫反射天光也会得到三倍增益。设为 0 会释放探针场。正值不改变平行光、天空可见率和镜面增益。天空镜面反射会按反射方向与开口方向的夹角衰减，在可见率低于 0.125 时额外平滑衰减。局部反射和自发光不参与该衰减。
- 程序天空和物理大气关联平行光时，环境光和局部探针捕获保留散射，太阳圆盘由平行光单独提供照明。可见天空仍显示圆盘。手动太阳、无关联光源的天空和 HDR 贴图保持原样。已打开的场景可用 **Refresh maps** 刷新环境光。已有烘焙探针需要重新烘焙才能更新捕获结果。

在应用线程使用 `SDFGISettings.setLinkProbeSpacing(true)` 并调用 `SDFGIAppState.setSettings`。完整的切换和恢复示例见 `SDFGISettings`。可用以下命令运行 Vulkan 自动检查。

```powershell
./gradlew.bat :jme3-examples:sdfGiVulkanSmoke '-Psdfgi.gpuDistanceField=true' '-Psdfgi.surfaceCards=false' '-Psdfgi.voxelOcclusion=true' '-Psdfgi.gpuGridSize=128' '-Psdfgi.visibilityGridSize=128' '-Psdfgi.halfJumpFlood=true' '-Psdfgi.halfVisibility=true' '-Psdfgi.linkProbeSpacing=true' '-Psdfgi.minCellSize=0.125' '-Psdfgi.bounceCount=4'
```

### 每个场景独立设置

在 SceneComposer 的 **WorldSetting → SDFGI** 中，勾选 **Probe spacing** 左侧的覆盖框，输入间距，点击 **Apply** 后用 **Ctrl+S** 保存 J3O。未勾选项保持继承项目。再次取消勾选并应用可恢复单项继承，**Inherit all** 恢复全部继承。项目文件和链接模型保持原值。间距或有效体素布局改变会重建探针，等待 Coverage 收敛后比较。

直接使用 Java 时，在应用线程或 `Application.enqueue` 中执行。以下代码使用已加载场景根节点上的 `com.jme3.post.WorldSettings`。挂载多个场景时，主视口采用场景服务选出的活动 WorldSettings。禁用或移除后，重新选择有效配置。手动创建的独立视口可调用 `SDFGISettings.withOverrides` 自行合并。

```java
// 第一步：加载场景，按需创建世界设置。
Spatial scene = assetManager.loadModel("Scenes/Room.j3o");
WorldSettings world = scene.getControl(WorldSettings.class);
if (world == null) {
    world = new WorldSettings();
    scene.addControl(world);
}
// 第二步：只为该场景打开 SDFGI 并设置间距。
java.util.Properties local = world.getSdfGiOverrides();
local.setProperty("sdfgi.enabled", "true");
local.setProperty("sdfgi.baseProbeSpacing", "1.0");
world.setSdfGiOverrides(local);
// 第三步：挂载场景。若 J3O 已保存覆盖值，直接加载并挂载即可。
rootNode.attachChild(scene);
// 可选：调用 world.setSdfGiOverrides(null) 恢复项目默认值。
```

## 近场精度和转灯响应

在 **项目属性 → Render → SDFGI** 设置默认值。**WorldSetting → SDFGI** 提供同名场景覆盖。对小房间可以从下列配置开始，应用后等待覆盖稳定。既有项目默认使用每轴 64 格和自动格长。

```properties
sdfgi.enabled=true
sdfgi.gpuDistanceField=true
sdfgi.surfaceCards=false
sdfgi.sharedVoxelization=false
sdfgi.voxelOcclusion=true
sdfgi.baseProbeSpacing=1
sdfgi.minCellSize=0.125
sdfgi.gpuGridSize=128
```

- **Min cell size** 是最近一级的格长，单位为世界单位。0 恢复自动值，显式范围为 0.015625 到 64。此项也能调整 CPU 格长。**GPU grid size** 是两级独立 GPU 近场每轴格数，可选 64 或 128。两项都独立于探针间距。共享体素化启用时沿用固定比例，关闭共享后恢复用户值。
- 上例两级覆盖边长为 16 和 32。独立 GPU 网格从 64 调到 128，相同覆盖范围内格长减半，单级体素数增至 8 倍。无卡片模式下，距离纹理、种子和临时缓冲约从 14 增至 112 MiB，不含三角形和探针。CPU 远场与遮挡网格每轴仍为 64。调整格长和网格无需重烘模型。
- **Probes per frame** 控制每帧最多更新多少个探针。转灯时优先更新视锥附近能影响不透明表面的探针，继续给常规轮转保留预算。默认 256 × 64 条射线。若希望更快跟随，可试 512 × 32，总射线数相同，单次估计更嘈杂，实际成本可能不同。正的 **GPU target (ms)** 可能降低每帧配额。**Hysteresis** 控制历史融合，0 关闭历史与方向交错。
- **Visualize → SDFGI → Visibility cells** 展示遮挡格。开启 **GPU near field** 后，选 **GPU near field distance cells** 查看两个实际距离环的近表面格子。关闭 **Near surface cards** 后，还可查看 **GPU mesh albedo**、**GPU mesh world normals** 和 **GPU mesh emission**。这些视图不要求启用体素遮挡。切回 **Use scene / project settings** 恢复正常画面。

## 已烘焙场景的推荐起点

在 SDK 的 **项目属性 → Render → SDFGI** 应用下列配置，或更新资产目录
`Render/project.properties` 中的同名键。保留文件中的其他设置。以下示例适合已有
模型 SDF 和六向表面卡片的桌面场景。项目默认关闭 SDFGI。

```properties
sdfgi.enabled=true
sdfgi.gpuDistanceField=true
sdfgi.surfaceCards=true
sdfgi.farField=true
sdfgi.asyncFarField=true
sdfgi.voxelOcclusion=true
sdfgi.sharedVoxelization=false
sdfgi.baseProbeSpacing=1.0
sdfgi.raysPerProbe=64
sdfgi.maxProbesPerFrame=256
```

- **Probe spacing** 是最近一级探针在世界空间的间距。三级间距依次为 1、2、4。
  用 **Coverage** 确认目标在覆盖范围内。每帧最多更新 256 个探针，每个探针发射 64 条射线。
- **Near surface cards** 仅控制 GPU 近景的表面来源。没有烘焙数据时，可将
  `surfaceCards`、`farField` 和 `asyncFarField` 三个选项关闭，使用常驻刚性网格。
  远景需要烘焙的 SDF 和卡片。
- **Shared voxelization** 需要 **GPU near field** 和 **Voxel visibility** 同时开启。
  近景卡片开关独立。共享模式多用约 4 MiB，在 TestSDFGI2 跨八格的测试中独立生成更快，
  建议先关闭共享，按相同相机路线比较两种设置。

### 在 Java 中切换共享体素化

导入 `com.jme3.scene.plugins.sdf.SDFGIAppState`，将下面的方法放入
`SimpleApplication` 子类。在应用线程上分别调用 `setSharedVoxels(true)`
和 `setSharedVoxels(false)`。从其他线程调用时用 `Application.enqueue`。

```java
private void setSharedVoxels(boolean enabled) {
    // 第一步：获取通过项目配置自动挂载的状态。
    SDFGIAppState gi = stateManager.getState(SDFGIAppState.class);
    if (gi == null) {
        return;
    }
    // 第二步：按需切换，保留其他参数。下次视口更新会重建生效的网格。
    gi.setSharedVoxelization(enabled);
}
```

切换后等待探针重新收敛再比较。前置条件未满足时仅记录选择。若要撤销所有临时参数，
调用 `gi.clearOverrides()` 恢复当前场景与项目合并后的配置，手动创建的状态恢复创建时的配置。上述调用不改写项目文件。

## 完整配置及默认值

下例仅将 `sdfgi.enabled` 从默认的 `false` 改为 `true`。与上面的推荐配置二选一。

```properties
sdfgi.enabled=true
sdfgi.baseProbeSpacing=1
sdfgi.minCellSize=0
sdfgi.gpuGridSize=64
sdfgi.probeCascades=3
sdfgi.maxProbesPerFrame=256
sdfgi.raysPerProbe=64
sdfgi.maxTraceSteps=32
sdfgi.gpuTargetMs=0
sdfgi.hysteresis=0.9
sdfgi.normalBias=0.2
sdfgi.intensity=1
sdfgi.halfResolution=false
sdfgi.gpuDistanceField=false
sdfgi.surfaceCards=true
sdfgi.farField=true
sdfgi.asyncFarField=false
sdfgi.voxelOcclusion=false
sdfgi.sharedVoxelization=false
sdfgi.sdfShadows=false
sdfgi.worldIndex=
sdfgi.streamMiB=128
```

导入 `com.jme3.scene.plugins.sdf.*` 和 `com.jme3.renderer.RenderPath`。在应用线程上操作，其他线程使用 `Application.enqueue`。自定义宿主可按示例手动挂载，勿重复挂载到同一视口。

```java
// 第一步：在 simpleInitApp() 中选用延迟渲染并加载项目的烘焙模型。
viewPort.setRenderPath(RenderPath.TiledDeferredGPU);
rootNode.attachChild(assetManager.loadModel("Scenes/Baked.j3o"));
SDFGIAppState gi = stateManager.getState(SDFGIAppState.class);
if (gi == null) {
    SDFGISettings options = new SDFGISettings();
    options.setEnabled(true);
    gi = new SDFGIAppState(rootNode, viewPort, options);
    stateManager.attach(gi);
}
// 第二步：按帧调节预算。修改配置副本后需要显式应用。
SDFGISettings options = gi.getEffectiveSettings();
options.setMaxProbesPerFrame(256);
options.setRaysPerProbe(64);
options.setGpuTargetMs(0.5f);
gi.setSettings(options);
// 第三步：调试时可调用 gi.setDebugMode(1) 和 gi.setFrozen(true)。
// 第四步：调用 gi.setFrozen(false)、gi.setDebugMode(0)、gi.clearOverrides() 恢复。
// 第五步：需要完全撤下时调用 gi.setEnabled(false)，重启会重新积累历史。
```

服务读取到缺失或错误的配置时保持关闭。强度为零会在下一次视口更新释放资源。默认路径缺少卡片和 SDF 时保留原有照明。更改级联、间距、索引或流送预算会重建数据。冻结保留网格的世界位置，`resetHistory()` 在下次非冻结更新时生效。调试模式 1 至 7 依次为间接光、级联、可见性、覆盖、重定位、辐照度球、距离矩球。Forward 用一次实例化绘制叠加探针球，延迟路径用深度遍历。靠近相机时球体缩小，避免遮住整个视口。模式 8 查看遮挡格，9 查看 GPU 距离近表面，10 至 12 查看近场网格底色、世界法线、自发光。切回 0 恢复光照。

在渲染线程的帧间切换路径，保留探针和历史。示例中的透明面板只接收漫反射间接光。没有烘焙数据时不会参与追踪。透射、折射和透明阴影需另行处理。

```java
// 第一步：在已启用 SDFGI 的场景里保存路径，切换到 Forward。
RenderPath previous = viewPort.getRenderPath();
viewPort.setRenderPath(RenderPath.Forward);
// 第二步：使用内置受光材质，保持普通 Alpha 混合。
Material pane = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
pane.setFloat("Metallic", 0f);
pane.setColor("BaseColor", new ColorRGBA(1f, 1f, 1f, 0.5f));
pane.getAdditionalRenderState().setBlendMode(RenderState.BlendMode.Alpha);
pane.getAdditionalRenderState().setDepthWrite(false);
Geometry panel = new Geometry("Pane", new Quad(2f, 2f));
panel.setMaterial(pane);
panel.setQueueBucket(RenderQueue.Bucket.Transparent);
rootNode.attachChild(panel);
// 第三步：在后续帧恢复先前路径，延迟视口中的透明队列仍使用 Forward。
viewPort.setRenderPath(previous);
```

## 实现与性能边界

本地 Godot 检出树的 `version.py` 标记为 4.1.0 dev。参考 `servers/rendering/renderer_rd/environment/gi.cpp`、`shaders/environment/sdfgi_preprocess.glsl`、`sdfgi_direct_light.glsl` 和 `sdfgi_integrate.glsl` 的级联更新、区域失效及分帧积分。jME 直接使用自己的模型 SDF 和六向卡片，沿用 `Common/ShaderLib/GI/ProbeMath.glsllib` 的八面体映射、切比雪夫估计和三线性权重。具体实现见 `SdfGiProcessor`、`Update.comp`、`SdfGiTrace.glsllib`、`SdfGiLighting` 和 `SdfGi.glsllib`。

- 默认由 CPU 通过场景索引更新三级 64³ 环形全局距离场。常规移动仅合成新切片和变更区域，传送可能完整更新。局部细化池最多容纳 8 个独立模型距离场，每轴上限 64。1024² 属性图集每帧最多上传 4 张卡和 2 MiB 卡片像素，初次分配、索引、距离场另计。最多 1024 条几何记录，普通叶 8 个候选，额外 64 KiB 可容纳 682 个密集叶，每叶 24 个候选。关注 `getStatus()` 的 missing 和 overflow。
- GPU 近景使用网格且关闭远景时才完全跳过卡片更新。即使关闭 **Near surface cards**，启用 **CPU far field + cards** 仍需远景卡片。图集饱和后，`missing` 可以保持非零。相同请求顺序下只重试受每帧上传预算限制的卡片，能放进空隙的小卡片仍会被加载。候选增减、距离排序变化或字节预算变化会重新评估。无需关闭远景或提高预算来避免重复搜索。
- 每个探针级联为 16³，间距逐级翻倍。冷启动按级联轮转两遍，各层从中心向外填充，随后按 4∶2∶1 分配近中远层的常规预算。滚动复用重叠槽，优先更新新进入的薄层。每组 64 个线程。GPU 通过全局距离、局部模型、候选表和卡片深度确认命中，在命中点计算自发光及最多前 8 个受支持光源的漫反射与近似遮挡。支持方向光、点光、聚光。无单独的全表面受光缓存。
- 默认每次更新每个探针发射 64 条射线。同一探针先后两次更新取互补的球面方向，两批合并后对 9 个球谐系数做时间融合，按 1、2/3、1/4 过滤各频带，写回原来的漫反射图集。每级新增历史缓冲约 3.56 MiB，三级约 10.69 MiB。`hysteresis=0` 使用固定方向，关闭交错与历史融合。调整射线数、步数或切换零历史模式时，在下一次更新对应槽位时重新开始采样。
- 距离梯度用于重定位。两个 RGBA16F 图集保存 E/π、天空可见性、距离一二阶矩、量化前方差和光源版本。6×6 八面体有效区域带 1 像素镜像边框。光源变化时，位置有效的探针在第一批最多保留 35% 的已过滤光照。第二批用新光源的互补方向替换临时值，原始辐射数据按光源版本隔离。新卡片或局部 SDF 页到达后，继续显示现有结果。上传结束后优先刷新已有槽，先处理新进入的薄层，保留至少一半配额用于常规轮转。每个槽在下一次按预算更新时替换旧数据，避免持续混入缺页时计算的辐照度和距离矩。场景完全更换、传送、手动重置时清理失效槽位。普通刚体变换按更新预算逐渐收敛。
- 内置 Lighting 和 PBRLighting 共享八邻居插值，级联根据相机的连续位置在相邻网格共同覆盖的范围内混合，避免滚动时整格切换。保留原有直接光、镜面和烘焙优先级。延迟路径中 Lighting 需要逐像素光照。半分辨率用深度和法线引导重建，不兼容的采样点回退全分辨率。半分辨率需 18 个纹理单元，混合烘焙探针时全分辨率需 23 个，半分辨率需 25 个。多天空批次只接管首个适用天空。
- Forward 和延迟视口的透明队列按片元自身位置全分辨率查询，首个光照批次叠加一次间接光。使用三张纹理，采样器预算不足时保留原材质光照。仅接收 SDFGI 的 Forward 绘制跳过整段材质回放，以免复用旧网格。无光照材质和未接入的自定义着色器不自动采样。透明层重叠会增加片元成本。
- Coverage 显示有效探针覆盖。Visibility 显示按三线性权重混合的方向可见性。偏移后的采样点用于定位网格和查询可见性，朝向按实际表面到重定位探针计算。表面背侧权重为零，近半格内的方向权重平滑衰减。当可见权重相对同侧权重过低时，平滑转入同侧漫反射估计，保留天空遮挡。体素路径采用同侧估计与可见估计的连续混合，同侧占比为有效可见权重缺口的四次方。距离矩路径在最近一级使用更窄的过渡区。前方有效权重趋近零时，逐渐借用下一级的结果。所有级都没有可用探针时仍无法恢复光照。同侧仍可能有其他遮挡物，因此仍需检查薄墙与转角。
- 体素可见性图集的第三段用 R 保存六位面掩码，用 GBA 保存三个轴的有向覆盖率，环绕边界也写入相同数据。接收点在表面切平面上做四点滤波，遇到另一面墙或地板时，若四个采样点对同一探针的可见性明显不一致，按探针穿过相邻面的距离平滑降低大面积天空开口的权重。小开口和四点一致的可见路径保留原有权重。只用剩下的天空权重重建开口方向与漫射天光，避免墙脚出现一条亮边。反弹光继续使用原来的路径可见率。可见路径充足时，既无反弹光也看不到天空的探针在漫反射归一化中保留至少八分之一的原权重。所有样本都为零时仍为黑色。这个修正无需修改场景选项或加密探针。更新时一起替换 `VoxelVisibility.comp` 和 `SdfGi.glsllib`，重新加载场景以重建体素图集。
- 体素路径直接使用可见度。距离矩路径用已有射线按方向积分，优先保留近处遮挡，限制单次极近命中的影响。接收时只压低小于 0.25 的切比雪夫可见度。两种路径都以八个探针估计可见度，级联过渡时分别采样相邻级。开启遮挡时，若有效路径稀少且表面同侧有未受光的探针，沿表面补采反弹光，并按受阻程度限制补偿。体素路径用已有四次切平面采样的最低可见率判断同侧非空探针是否稳定可见，降低重复的接触遮暗。内圈可见权重充足时，逐渐减弱外圈补采导致的亮度损失，保留补采带来的反弹光。关闭遮挡后始终使用较宽的插值范围。两者最多补采三个相邻面上的 12 个探针。每个轴沿表面方向使用二次样条修正，在法线方向保留线性范围。同一探针跨网格面时，内外侧的样条余量使用相同衰减。外圈探针不参与天光遮挡，防止复用另一个探针的体素通道。
- 独立 GPU 最近一级默认使用 64³ 距离场。自动格长下，每个探针间距对应 4 至 8 格，格长取 0.25 世界单位并限制在基础间距的 1/8 至 1/4 之间。默认后两级格长依次翻倍。选择 128³ 时两级 GPU 格长为 g、2g，第三级 CPU 用 64³ 和 8g 维持覆盖边长逐级翻倍。默认间距改为 2 时格长为 0.25、0.5、1，外层覆盖边长约 64。能容纳当前几何快照的轴尽量保留七格传播余量，细级至多偏移半个网格，中级至多移动一个区段以包住细级。大场景装不下的轴仍随相机滚动。对于小于九个探针间隔的独立 GPU 场景，近级探针中心在有限范围内跟随场景包围盒，减少退镜时的级联切换。流送世界维持相机跟随。
- 独立 GPU 的远场覆盖相应缩小。探针射线最长不超过最外层距离场的 24 格，超出场或耗尽步数仍记为未知。探针网格可延伸到距离场外，建议用 Coverage 检查实际有效范围。滚动或上传后，移动中保留配置的历史权重，停下后在最慢一级的轮转预算内把历史权重上限降至 0.125。
- 在相同网格布局下从体素遮挡切回距离矩，分帧补齐距离矩之前继续使用有效的体素可见性。冻结时只补缺失的距离矩。模式 7 可直接观察未完成的距离矩。
- `gpuTargetMs` 为可选的更新软目标，异步查询，每四帧至多一次，已有计时器工作时避免嵌套。零或不支持查询时使用固定预算。它不限制全屏接收、CPU 合成、流送或呈现。调低探针数会减慢收敛，无法消除全屏接收成本。
- 无符号距离、薄墙、低分辨率网格、六向卡片盲区和透明孔洞会影响遮挡。卡片模式缺卡的已知命中仍遮挡，但没有反弹颜色。默认路径下未烘焙刚体或骨骼变形不提供精确动态遮挡。范围不含屏幕空间 GI 或 SDF 镜面反射。

## 近景、远景和遮挡的独立开关

进入项目属性 **Render → SDFGI**。表里的组合都要求 `sdfgi.enabled=true`。默认保留两级 CPU 近景、一级 CPU 远景和烘焙卡片。所有开关均可用 `SDFGISettings` 配置。

|近景|gpuDistanceField|surfaceCards|farField|命中和回退|
|---|---|---|---|---|
|CPU 合并|false|忽略|true 或 false|CPU 级始终使用已烘焙的 SDF 和卡片|
|GPU 生成距离|true|true|true 或 false|近景用常驻网格生成距离种子，命中点用原有模型局部场和六向卡片细化|
|GPU 生成距离和表面记录|true|false|true|近景使用不透明三角形材质和几何法线，远景保留 CPU 距离和卡片|
|仅 GPU 近景|true|false|false|允许未烘焙刚性网格，不提交卡片和局部场|

- `farField=false` 停止第三级合成，收缩候选查询。远景和近景共用卡片池。未开启远景时，中级场外的射线标记为未知。探针级联数仍由 `probeCascades` 控制。
- `asyncFarField=true` 让单个后台线程根据不可变快照计算远景每轴最多四格的小幅滚动，渲染线程校验版本再上传。首帧、刚体改动和传送同步。远景关闭时没有异步任务。
- `voxelOcclusion=true` 改用 3D 体素可见性。每个探针间隔按分辨率分为 4³ 或 8³ 格，只在更新块时从八个角开始，按曼哈顿距离在工作组共享内存中逐层传播。空气格平均靠近角点的轴向邻居，实体格阻断传播，最后按表面朝向从外侧取值。空块跳过传播。两个 RGBA8 区域以探针世界坐标的奇偶性排列，每个区域沿表面切平面做四次三线性采样，分别环绕地址。半分辨率传播时，2³ 子格的占用量决定通行权重，至少四格有表面时完全阻断。角点首格被保守体素化覆盖时，允许向暴露侧的邻接空气格起算。灰度可见性图可直接对照。它近似到规则探针中心，重定位仍用于接收朝向和实射。遮挡数据可按新进入的探针块滚动更新。几何变化时重建。第三个区域保存六位朝向供 **Visualize → SDFGI → Visibility cells** 使用，蓝、黄、紫表示从近到远的级联。调试模式 8 即使在距离矩方案下也会临时生成格子。普通体素更新和模式 5、6 跳过距离矩积分、方差和图集写入。模式 7 按预算补齐距离矩，未补齐的球暂时隐藏。冻结时也能补齐，不改辐照度。切回正常体素模式后重新跳过距离矩。
- `sharedVoxelization=true` 需要同时启用 `gpuDistanceField` 和 `voxelOcclusion`。默认关闭。在 SDK 的 **Render → SDFGI** 设置，或在渲染线程上调用 `state.setSharedVoxelization(true)`，再传入 `false` 恢复独立调度。切换有效状态会重建网格。每个距离格打包 2×2×2 个细格的六向面标记，占两个额外的 32 位字，两级合计 4 MiB。遮挡视口能对齐时复用对应的近景细格，其余级联仍独立体素化。卡片开启时不写颜色和自发光。
- `sdfShadows=true` 在启用 SDFGI 的视口给内置受光模型增加方向光局部接触阴影。设置接收方的 `ShadowMode.Receive` 或 `CastAndReceive`，只想测试此方案时用前者。需要多三个片元采样器，最多走 16 步，场外、薄片和掠射角可能漏光。独立于探针命中点的短程遮挡。优先保留已有阴影和烘焙接收规则。
- 两级 GPU 近场默认各用 64³ 格，也可独立配置为每级 128³。计算着色器按三角形主轴投影并做边界相交检查，卡片模式将格内最近点量化到八分之一格。两种模式按 4、2、1 步长做窄带跳跃洪泛。卡片模式不写表面材质。相机按八格对齐滚动。在 64³ 环形网格内保留重叠种子，只写新进入的薄层。单轴移动八格时新增 32,768 格，保留 229,376 格。三轮传播还需覆盖移出和移入两端各七格的影响范围，并为后续读取和工作组对齐扩边。该例共调度 5,632 个传播工作组，全量为 12,288 个。快速移动、几何快照变化或大坐标舍入导致槽位不匹配时，受影响级别回退全量更新。关闭卡片时按主轴的正负保存两个表面索引，计算着色器将平面、常量底色和自发光写入共享表。无卡片的独立近场在 GPU 整数纹理保存两个朝向的三角形编号。最后一次传播使用三角形平面校正格内距离，避免贴近地面的探针把全部射线判为阻塞。此模式不复现贴图、法线图、透明裁剪和骨骼动画。
- 输入为驻留的刚性三角形网格，CPU 只在更新快照时展开顶点并上传。GPU 为每 64 个连续三角形计算一个包围盒，按网格范围和新增区域跳过整组无关三角形。保留原始三角形顺序和表面索引，组内三角形相距较远时剔除收益较低。缓冲上限 1,048,576 个三角形，位置和辅助数据每三角形 48 字节，无卡片时另有 32 字节 GPU 表面记录。代理缺网格、格式不支持或超预算时回退到可用的烘焙数据和距离矩，原因在 Viewer 状态中。没有可用数据时保留原照明。烘焙模型的内部材质或网格变动后应重新烘焙。大范围场景应分块，单个大模型会增加重建和上传成本。

### 与本地 Godot SDFGI 方案的差别

《Godot SDFGI plan for 4.1》第 10–12、21 页描述了独立的 16×16 八面体方向深度、距离矩可见性和体素 DDA。第 12 页示例标注 McGuire。当前本地 4.1.0 dev 源码的 `shaders/environment/gi.glsl` 和 `shaders/scene_forward_gi_inc.glsl` 采用三线性与法线朝向权重。启用可选遮挡后，按探针格点奇偶取 3D 纹理通道，乘以至少 0.01 的遮挡系数。`sdfgi_preprocess.glsl` 在 8 格间距内传播并平均相邻体素的可见性，再按表面朝向处理实体，每项打包为 4 位。`scene/resources/environment.h` 默认关闭该选项。该检出树的 SDFGI 遮挡路径没有距离矩切比雪夫评估。

本地 `environment/gi.cpp` 的 `SDFGI::update` 按轴跟踪 `dirty_regions`，位移越界或脏体积大于保留体积一半时整级更新。`sdfgi_preprocess.glsl` 移动已有体素和遮挡数据。jME 通过环形地址保留种子，同时按有限传播半径更新距离。`sdfgi_integrate.glsl` 按世界探针位置确定方向偏移，按 `history_index` 交错发射射线，从累计值中减去旧样本再加上新样本。jME 按探针实际更新次数交错方向，复用最近两批射线的积分结果，再对球谐系数做指数融合。接收端在新槽未就绪时借用粗一级的结果。没有为每帧保存独立的球谐历史，也没有将粗级光照写进细级槽。

该版本的 `GI::SDFGI::create` 分配固定大小的局部三维网格。默认启用 SDFGI 后有四级，每级 128³。X/Z 格长从 0.2 开始逐级翻倍，覆盖边长依次为 25.6、51.2、102.4 和 204.8 个世界单位。Y 轴按设置缩放。`_render_sdfgi` 对待更新的区域做三轴正交投影，`MODE_RENDER_SDF` 写入占用、颜色、自发光和六向朝向位。`GI::SDFGI::update` 按相机位置移动级联，复用重叠区域，脏区过大时重建。地图范围不决定这个局部缓存的分配量。

按纹理格式估算，打包遮挡纹理是 R16_UINT，宽度翻倍，深度乘级联数。四级共 32 MiB，四份 R8 距离场共 8 MiB。另有共用的八份 R8 遮挡工作纹理共 16 MiB，以及光照、跳跃洪泛、表面数据和历史缓存等开销。这里的遮挡开关控制接收时采样，该检出树在创建 SDFGI 资源时已分配遮挡纹理。以上为源码布局推算，不能作为实际总显存读数。

## 大世界和地形

已有内嵌烘焙时可留空索引。外部代理索引可让未加载可见网格的区域提前提供 GI。下面代码在离线工具的场景线程执行。每个烘焙根单独登记，共用相同内容的实例复用文件。

```java
// 第一步：完成烘焙和所有父子变换。
world.updateGeometricState();
java.nio.file.Path assets = java.nio.file.Path.of("assets");
SdfGiWorld index = new SdfGiWorld();
// 第二步：逐块登记，单个大建筑应在制作时拆成合适的块。
index.add(world.getChild("House-A"), assets, "GI/Chunks");
index.add(world.getChild("House-B"), assets, "GI/Chunks");
// 第三步：发布新的索引文件，原文件不会被覆盖。
index.save(assets.resolve("GI/City-v1.j3o"));
```

把索引和分块一起打包，设置 `sdfgi.worldIndex=GI/City-v1.j3o`。还原时清空该键。索引同步加载，两个工作线程异步读块，最多 4 个在途、每帧激活 8 个实例，按距离选取至多 1024 个。内存预算计入唯一烘焙内容及在途预留，导入临时内存、可见模型、GPU 资源另计。只有可见模型去除重复内嵌烘焙时才能节省对应 CPU 内存。相同几何哈希与变换时内嵌优先。移动物体不要同时保留静态代理。缺失分块暂时没有对应遮挡。

地形示例用 TerrainQuad 降采样的静态代理和代表材质。编辑地形后重新烘焙。运行时仍受浮点坐标精度限制，超远世界应配合项目自己的原点管理。测试中的 8192 单位传送不涵盖所有世界尺度。

## 复测

在仓库根执行。OpenGL 会在 `build/sdfgi` 生成测试房间和地形资源，Vulkan 任务自动依赖对应的 OpenGL 任务。

```powershell
./gradlew.bat :jme3-examples:sdfGiDemo
./gradlew.bat :jme3-examples:sdfGiVulkanClipmap
./gradlew.bat :jme3-examples:sdfGiVulkanClipmap '-Psdfgi.profileScroll=true' '-Psdfgi.surfaceCards=false' '-Psdfgi.voxelOcclusion=true' '-Psdfgi.sharedVoxelization=true'
./gradlew.bat :jme3-examples:sdfGiVulkanSmoke '-Psdfgi.width=1600' '-Psdfgi.height=900' '-Psdfgi.gpuDistanceField=true' '-Psdfgi.voxelOcclusion=true' '-Psdfgi.sharedVoxelization=true' '-Psdfgi.cells=true'
./gradlew.bat :jme3-examples:sdfGiVulkanSmoke :jme3-examples:sdfGiTerrainVulkanSmoke
./gradlew.bat :jme3-examples:sdfGiVulkanSmoke -PsdfgiHalf=true
./gradlew.bat :jme3-plugins:test --tests 'com.jme3.scene.plugins.sdf.*' :jme3-core:test --tests 'com.jme3.renderer.deferred.*' --tests '*HalfResolutionProbeGiTest' --tests '*TechniqueStaticProbeGiTest'
./gradlew.bat :jme3-examples:sdfGiBenchmark -PsdfgiBackend=Vulkan '-Psdfgi.width=1600' '-Psdfgi.height=900'
./gradlew.bat :jme3-examples:sdfGiBenchmark -PsdfgiBackend=Vulkan -PsdfgiWindow=true '-Psdfgi.width=1600' '-Psdfgi.height=900' '-Psdfgi.forward=true'
```

交互示例 G 开关，V 切换调试模式，F 冻结，L 切灯，P 切换 Forward 和 TiledDeferredGPU，T 显示或隐藏两块 50% 透明面板。基准默认使用 TiledDeferredGPU 和离屏 GPU 时间戳，添加 `'-Psdfgi.forward=true'` 测 Forward，添加 `-PsdfgiWindow=true` 测窗口，默认不开全屏。另有 `sdfgi.move`、`sdfgi.samples`、`sdfgi.warmup` 和 OpenGL 窗口的 `sdfgi.phases` 属性。要测项目资产，传入 `sdfgi.assets` 和 `sdfgi.model` 并提供资产所需的运行库。示例的外部模型机位按中庭尺度布置。外部场景的 `--verify` 在内存中临时绕过后处理，隔离曝光历史对体素图的影响。计时阶段保留原有后处理且不截图。读回比较使用线性 RGB8，预览 PNG 转到 sRGB。

### 实际场景往返回放

在仓库根执行下列命令，替换项目资产目录和场景路径。示例 `jme3test.sdf.TestSdfGiSceneReplay` 使用固定时间步，默认在近景稳定 192 帧，向远景移动 96 帧，停留 192 帧后原路返回。场景文件保持原值。每次回放在 `build/sdfgi-replay` 下新建目录保存七张截图。读回会阻塞渲染，计时请使用上面的基准。

```powershell
./gradlew.bat :jme3-examples:sdfGiSceneReplay '-Psdfgi.assets=E:/MyWorks/JmonkeyProjects/TestGame/assets' '-Psdfgi.model=Scenes/TestSDFGI2.j3o' '-Psdfgi.vulkan=true' '-Psdfgi.forward=true' '-Psdfgi.gpuDistanceField=true' '-Psdfgi.voxelOcclusion=true' '-Psdfgi.spacing=1'
```

使用 Minie 保存的场景还需将匹配的 Minie、Heart、sim-math 和平台 JAR 按系统类路径分隔符拼接为 `-Psdfgi.minieClasspath`。可通过 `-Psdfgi.nativeLibrary` 预加载对应的 Bullet 本地库，通过 `-Psdfgi.nativeDir` 指向已解压的 LWJGL 目录。其他场景用 `-Psdfgi.near=x,y,z`、`-Psdfgi.far=x,y,z`、`-Psdfgi.dir=x,y,z` 指定机位和方向。

可选的 `-Psdfgi.wallCheck=x,y,width,height` 在起点和返回稳定后检查同一块连续受光的平墙（原点在截图左上角）。每行分别计算最低亮度和最大的相邻横向亮度差，再取各自的中位数。前者低于 1 或后者大于 16 个 sRGB8 亮度码时测试失败。不要跨过物体轮廓、纹理或真实阴影边界。省略该选项可恢复通用回放。以下示例使用本地 TestSDFGI 房间，按需要追加上面的运行库参数。

```powershell
./gradlew.bat :jme3-examples:sdfGiSceneReplay '-Psdfgi.assets=E:/MyWorks/JmonkeyProjects/TestGame/assets' '-Psdfgi.model=Scenes/TestSDFGI.j3o' '-Psdfgi.vulkan=true' '-Psdfgi.gpuDistanceField=true' '-Psdfgi.voxelOcclusion=true' '-Psdfgi.spacing=2' '-Psdfgi.raysPerProbe=16' '-Psdfgi.near=-4.25,3.9,1.25' '-Psdfgi.dir=0.845,-0.25,0.465' '-Psdfgi.far=-6.6295,5.572,-1.6033' '-Psdfgi.wallCheck=948,270,112,295'
```

### 2026-12-17 移动视角与接触面复测

上面的房间回放追加 `-Psdfgi.raw=true` 可排除曝光等后处理的影响。间距 2、每探针 16 条射线、独立 GPU 距离场、体素遮挡下，返回停稳后全图与起点相同。起点和返回时墙面检查区的行最大横向亮度差中位数均为 0.928 个 sRGB8 亮度码。

另一次独立引擎测试以 1600×900、Vulkan TiledDeferredGPU 读取同一场景的间接光。固定时间步，关闭后处理，从 `(-2.2664, 3.7309, 2.7499)` 移至 `(-11.9998, 6.8669, -7.5511)` 后返回，单程 96 帧。在墙面取 45×7 个固定世界坐标点，按投影位置双线性读取线性亮度。每条路线有 55,684 个落在画面内的读数。下表的帧间变化按同方向连续两帧计算，往返均差按同机位同一点计算，均取绝对值。

| 遮挡 | 间距 | 射线数 | 帧间变化 P99 | 帧间最大变化 | 往返均差 |
|---|---:|---:|---:|---:|---:|
| 体素 | 1 | 64 | 0.00227 | 0.01217 | 0.00028 |
| 体素 | 2 | 16 | 0.00238 | 0.00280 | < 0.00001 |
| 距离矩 | 1 | 64 | 0.00220 | 0.01222 | 0.00035 |

三组均未在该采样区发现纯黑点。数值只代表所测墙面与路线。静止灯光下的收敛结果不能推断持续变化的光源、超出距离场的远景或所有几何接缝。为避免在房间中频繁重建卡片索引，独立 GPU 模式对完全落在表内的单个静态模型最多复用八格的平移，索引按该范围保留候选。模型变化、裁剪或驻留失效仍会重建。

### 2026-12-16 独立 GPU 近景与遮挡切换复测

使用同一份 TestSDFGI2 场景和机位对照 `befa97b6f`。RTX 5080，Vulkan Forward，1600×900，三级探针，每帧 256 个探针，每探针 64 条射线，表面卡片与体素可见性开启，共享体素化关闭。下方为独立引擎测试，SDK 和 Godot 均未参与计时。

- 间距 1 的近景与远景纯黑像素占比分别从 11.67% 和 12.64% 降至 0.11% 和 0.29%。往返途中采样的八个画面从 7.64%–12.64% 降至 0.05%–0.69%。间距 2 的近景从 8.49% 降至 0.09%。这个指标受曝光和场景内容影响，只用于定位本场景大块全黑区域。
- 原地关闭体素可见性，首帧由全黑变为与切换前完全一致。第 48 帧完成距离矩切换，两种遮挡估计仍有差别。薄墙暗侧与亮侧的线性红通道之比为 0.21%（体素）和 2.13%（距离矩）。
- 离屏计时预热 300 帧，按关闭、开启、开启、关闭各测 600 帧。两段开启的 GPU 中位数均值从 1.576 增至 1.629 ms，P95 从 1.756 增至 1.821 ms，CPU 提交从 0.913 变为 0.901 ms。单独窗口测试的循环帧率从 619.34 变为 602.98 FPS。未单独测量桌面合成或物理显示时间。
- 快速移动仍有亮度滞后。固定时间步回放中，往返中点的 sRGB8 平均绝对差为 17.32，回到近景稳定后与起点相差 0.20。TestSDFGI 彩墙顶边在 Lit 视图仍有亮缝，单独显示间接光时消失。下方为更早版本的历史记录。

## 2026-12-16 探针稳定性与增量更新验收

- OpenGL 和 Vulkan 各做 84 帧逐格核对。四种卡片与共享开关组合分别与同机位独立全量重建比较，每帧覆盖两级共 524,288 个距离格和三级共 862,488 个含边框的可见性格。包含负坐标、跨轴移动、远距离跳转、几何变换和恢复。未发现差异。单轴移动八格的新增距离格计数单独断言。
- 默认预算的内置房间在第 134、158 帧对比未冻结的辐照度球，要求仍在调度且线性 RGB8 完全一致。强制切换 Forward 后还检查三种球体与普通光照不同、透明 Lighting 和 PBRLighting 仍接收间接光、关闭后恢复。Vulkan 薄墙暗侧与亮侧的红通道比值为体素 1.19%、距离矩 2.59%，均低于原 3% 门槛。
- 真实场景使用项目配置，在内存中额外开启共享。保留后处理，固定仿真步长为 1/60 秒。TestSDFGI 房间 Forward 和 TestSDFGI2 中庭 TiledDeferredGPU 预热后，各比较 24 对相邻帧。正常画面和持续更新的辐照度球均有 0 个变化的 sRGB8 像素。单独关闭后处理检查间接光。向后和向前各走 96 帧，向墙上 11 个固定世界坐标重投影。最大相邻帧线性亮度变化从 0.006999 和 0.006779 降到 0.000374 和 0.000374。跨级混合仍有渐变，回程平均变化从 0.000035 升到 0.000064。远机位左墙和后墙采样区的纯黑像素从 22.45% 和 0.63% 降至 0%。这些数据只覆盖该路线和机位。
- Windows RTX 5080，Vulkan，1600×900，TestSDFGI2 移动镜头，262,427 个三角形，GPU 网格表面、CPU 异步远景和体素可见性。与 `db409689cdba` 比较。每段预热 300 帧、计时 600 帧，依次关、开、开、关。下表保留两个开启段的实测值。GPU 时间戳来自离屏运行，提交耗时和应用 FPS 来自另一次窗口运行。未单独测量 Present。不同轮次关闭 GI 的基线波动较大，只比较本轮数据。

|方案|GPU 中位 ms|GPU P99 ms|窗口提交中位 ms|窗口 FPS|
|---|---|---|---|---|
|旧版|1.205 / 1.201|2.196 / 1.950|1.098 / 0.971|643 / 705|
|新版独立|1.213 / 1.212|1.988 / 1.876|1.087 / 0.991|646 / 746|
|新版共享|1.211 / 1.221|2.006 / 1.881|1.071 / 0.980|650 / 722|

本轮关 GI 时 GPU 各段中位数为 0.997–1.021 ms。开启后两种新版的 GPU P99 都下降，整帧 GPU 中位数略升。窗口吞吐受提交和呈现影响，共享开关维持默认关闭。

### 单轴滚动专项

`sdfgi.profileScroll=true` 在距离场边界两侧交替取 x=3.75 和 4.25。第一级每次移动 8 格，同时启用遮挡时更新一个探针间隔。Vulkan 预热 100 帧、计时 400 帧。使用同一份 TestSDFGI2 几何和计时入口，旧版加载原引擎和原着色器。下表均为 GPU 中位数 / P99，单位 ms。计时范围仅含第一级体素、距离传播及可选遮挡，无场景绘制、探针积分、CPU 索引和窗口呈现。

|近景表面|工作范围|旧版|新版独立|新版共享|
|---|---|---|---|---|
|网格|距离|0.884 / 1.372|0.230 / 0.384|不适用|
|网格|距离与遮挡|1.378 / 1.944|0.756 / 1.250|1.087 / 1.588|
|卡片|距离|1.165 / 1.680|0.274 / 0.287|不适用|
|卡片|距离与遮挡|1.610 / 2.222|0.749 / 1.089|1.119 / 1.567|

共享减少了遮挡对同一批三角形的重复处理，但需要覆盖更大的精细体素区域。该测试每次都跨距离场边界。只跨探针边界时，已经覆盖的精细数据可直接复用。不能用专项耗时推算整帧提升。

房间远机位停下后仍有少量历史收敛，24 对间接光帧中最大通道差 2/255，回到近机位时最大差 1/255。墙顶仍有细亮边。中庭文件保存的环境光为关闭，另在内存中临时打开环境光，复测正常光照和探针球各 24 对相邻帧，像素均一致。墙角、窗洞、强光和薄层的空间漏光仍需按项目验收。

### 探针调度和计算队列

当前 Vulkan 后端用同一条支持图形和计算的队列提交绘制与 Compute Shader。近景体素化、距离传播、体素可见性和探针追踪都可以由 GPU 完成。几何与网格原点稳定时可以复用距离场和可见性。探针更新后使用资源屏障，再由光照着色器采样。开启 `Async far updates` 时，最远级距离场的部分增量计算在 CPU 后台线程完成，首次构建和大跨度跳转仍同步处理。

**相机静止后仍会轮换探针。** 例如保持三级网格、每帧 256 个探针，`Light update frames` 与 GPU 时间目标均为 0。没有新区域、光照变化、表面流送等优先任务时，每级 16³ 个探针，初始 48 帧覆盖全部 12,288 个槽位一次，96 帧覆盖两次。预热后近、中、远三级按 4∶2∶1 轮换，完整一轮分别约需 28、56、112 帧。手动冻结会暂停常规更新。日志中的 `scheduled` 只统计已调度过的槽位，不能作为亮度或收敛度的判断依据。

同一槽位的射线方向在启用历史时按两组交替。无效槽位会被跳过。已发布的探针也可能没有回光，例如起点在体素阻挡带内，射线没有命中可着色的正面，也没看到天空。关闭 **Cached bounces** 时，每次访问独立追踪配置的反弹路径。开启后，后续反弹在命中点读取上一批已发布的缓存，当前批次计算结束后才写回。两种方式都需要有效光路，时间累积无法给始终受阻的探针补光。

### 墙脚的反弹光

在探针网格面附近，某个可见探针可能既看不到天空，也没有反弹光。它占据大部分插值权重时，墙脚容易出现沿接缝延伸的黑带。仅扩大采样范围又会把附近亮面的颜色带进走廊暗部。

启用体素遮挡时，接收端先比较两种结果。第一种按各探针的实际可见率累加反弹光。第二种假设所有探针的可见率相同，用表面同侧的反弹光乘以加权平均可见率。如果第一种结果不到第二种的一半，就不再额外补光。两者接近、空探针占比较高且可见非空探针权重不足时，才逐渐采用沿表面补采的线性均值来减轻黑带。非空权重达到表面同侧总权重的 3/16 时，这项修正降为零。原有的遮挡衰减和天光可见率仍然生效。

墙地交界还有另一种情况。沿表面取的四个可见性样本可能有一部分落到相邻墙体里。若仍按全部同侧探针计算稳定回光占比，空探针既会压低插值结果，又会使接触处的遮挡衰减过强。现在用四个采样点都能看到的非空探针权重，除以同侧非空探针的权重。分母至少保留同侧总权重的 1/8，防止微弱信号被过度放大。

当相邻面存在、亮探针的透光比例高于整体时，按相邻面的覆盖率逐渐改用可见探针中的空权重占比，分母下限同样为同侧总权重的 1/8。已有充足回光时减小补偿。沿表面补采时，只对三线性插值与补采范围重叠的空权重扣除四分之一。外围探针缺少可见性检查，保留全部权重以限制漏光。补采只用于漫反射，天光继续按原可见性计算。关闭遮挡后插值范围较宽，暗区也会扩散，不能把此时的明暗分布当作参考真值。

四个采样点跨到不同表面时，有可能每个点都能看到部分探针，却没有一条光路在四处都畅通。此时如果可见探针仍能传回预期的反弹光，就用同侧可见权重修正遮挡衰减，避免沿墙产生第二道暗线。反过来，在整体可见率较低、亮探针影响过大的区域，按同侧均值限制过亮的反弹光，缓和暗线旁的亮度突变。这个限制只会减小漫反射，整体可见率达到 5/8 就不再施加。

此修正沿用现有邻域，没有新建纹理或渲染阶段，也不增加追踪射线。沿用原来的 **Enable occlusion** 和 **Voxel visibility**，无需修改场景参数。从上一版更新 `SdfGi.glsllib` 后重新加载材质，再用相同曝光、光照和机位核对。若要比较关闭遮挡时的过渡，临时关闭 **Enable occlusion**，对比后重新勾选。

## 体素遮挡跨场景回归

对照使用本机 TestGame 的外部资源。场景和离屏截图不随引擎分发。检查工具只读已渲染的 PNG，需要 Python 3 和 Pillow。相机使用 45° 垂直视角和 0.01–500 裁剪范围，Vulkan Forward，三级探针，每帧 256 个，每个 64 条射线，两次反弹，体素可见性与距离网格均为 128³。保持原有曝光和色调映射，固定光照和时间步长，等探针覆盖和曝光稳定后输出无编辑器界面的 sRGB 图。

| 文件 | 位置 | 朝向 |
| --- | --- | --- |
| box/p2-lit.png | 2.6325, 3.3740, 3.3735 | -0.3494, -0.7250, 0.5936 |
| box/p3-lit.png | 3.8433, 2.6510, 7.4898 | -0.6229, -0.0517, -0.7806 |
| dense/p4-lit.png | -0.12, 4.30, 1.5 | -0.606, -0.23, 0.76 |
| dense/p5-lit.png | -1.046, 3.85, -1.75 | -0.087, -0.545, 0.833 |
| sky.png | -4.700453, 10.585599, -0.029894 | 0.8329, -0.5534, -0.0002 |
| arcade.png | 8.6999, 2.2611, 1.2881 | 0.0074, -0.2161, -0.9764 |
| hall.png | 9.9764, 5.6295, 0.7728 | -0.4334, -0.2540, -0.8647 |
| flight.png | -4.1102, 4.9867, 5.4916 | -0.54605, -0.17, -0.83775 |

- 前四张用 TestSDFGI，1212×580，格长 0.25，全分辨率可见性，box 间距 2，dense 间距 1。天光 0.2，GI 强度 3，平行光方向 (-0.7464108, -0.32822594, 0.57891154)。检查墙脚和箱底相对蓝色增量、绿墙重影与箱后横带。
- 中庭和拱廊用 TestSDFGI2，间距 4，格长 0.5，半分辨率传播，天光 0.5。中庭 1056×454，GI 强度 3，平行光方向 (-0.11599775, -0.97566867, 0.18605214)。拱廊暗部诊断 1060×442，GI 强度 1，平行光方向 (-0.1060268, -0.9605769, -0.2570027)，关闭后处理，在线性空间乘 160 后转 sRGB。用已验收的同机位参考图比较两侧墙、窗边、石盆后墙、墙角和地面。各通道均值允许 2 级加参考值的 5% 偏差。
- 飞船用 TestScene5，1616×696，改用延迟路径、缓存反弹和自动反弹次数，间距 4.6875，格长 0.5859375，GI 强度 1，半分辨率传播，启用异步远景卡片。对照转动相机至第 2651 帧的截图，检查藤蔓旁的立柱是否多出暗斑。

```shell
python tools/rgi/check-sdfgi-receivers.py --box box --dense dense --sky reference/sky.png sky.png --arcade reference/arcade.png arcade.png --flight reference/flight.png flight.png --hall reference/hall.png hall.png
```

窄黑带可能被矩形均值掩盖。`dense/p5-lit.png` 还沿箱后地面逐行检查绿色均值，在横坐标 704 至 739、纵坐标 310 至 378 的阴影内，最低行相对首行的降幅应在 10% 以内，相隔五行的差应在 10 个色阶以内。箱脚另沿斜边检查局部渐变，允许真实接触阴影。若只剩一排细小锯齿，可在诊断视口保留平行光，临时将 GI 和环境光强度都设为零，对照不同阴影贴图分辨率。对照后恢复原光照和阴影设置。

同一张图还要沿墙地交线检查第 308 至 350 行。逐行比较两侧各 4 个像素的绿色均值，墙侧至少保留地面一侧的 60%。沿墙侧再平移 1 至 11 个像素，均值相对交界处最多下降 6 级，防止黑线只是向外移动。这些坐标和容差只用于固定机位测试。

交线两侧同时发黑也可能通过上述检查。把各行按交线位置对齐后，横向比较接缝与向地面内侧平移 40 像素处的 4 像素宽条带。这个机位的接缝应保留地面绿色均值的 48% 至 85%。地面内侧 20 到 2 像素范围内，向接缝靠近时相对前面最低点的回升不得超过 2 级，以捕捉过度补光产生的亮边。

另将第 220 至 350 行分为三段，取交线两侧各 3 像素范围的最低值，与两侧约 10 像素处较暗的一边比较。只统计低于两边的部分，允许两个材质在接缝处存在亮度差。每段平均下陷最多 10 级，单行最多 15 级。再沿墙内侧第 8 至 13 像素检查平行暗纹，相对两旁的平均下陷最多 2 级，单行最多 6 级。

同一机位第 425 至 560 行的地面有平行光直射。按交线对齐后取地面侧 96 列的平均曲线，以离墙最远的 20 列为亮度基准，分别统计下降超过 10 级和 20 级的列数，限制在 48 和 32 像素内。这样可以区分整片暗区向外扩展和内侧颜色加深。这里测的是经过场景后处理的绿色通道，不能据此推算世界空间里的遮挡距离。

可选的 `--hall` 检查 TestSDFGI2 二楼走廊的地面和拱边。沿用中庭的光向、GI 强度和场景后处理，分辨率 1060×442。此项用来发现补光导致的局部亮斑。没有这组截图时可省略该参数。

数值检查只覆盖指定区域。还需对照整帧、其他视角和项目中的隔墙、屋顶测试。移动机位或修改光照、后处理后应重新选取区域并检查参考图。

## 距离矩、天光与薄墙回归

探针靠近表面时先用深度匹配的卡片估计外法线与间距，避免只按无符号场梯度把探针移到地板下。方向距离矩使用余弦 32 次方的窄核。接收时优先插值量化前的方差，避免相邻方向平均深度差异又被计入方差。旧的 RG 输入仍支持切比雪夫评估。

漫反射天空开启时，命中点用一次半球采样估计天光遮挡，按第一个可用环境光的球谐计算反弹。接收点使用带可见性权重的探针方向矩，沿天空开口取色，并用法线方向的辐照度约束亮度。远处天空镜面反射按方向矩估计的开口锥衰减。它仍是低频近似，不能分辨同一探针上的多个独立小开口。延迟路径用接收面的 gbuffer2.a 保存天空占原有底色的 RGB 比例，按 3/4/3 位量化，含自发光或局部反射的混合像素存在舍入误差。关闭 SDFGI 后沿用原材质。

探针更新复用已有逃逸射线。元数据图集右半区记录平均逃逸方向和立体角比例，每级增加 32 KiB，三级合计 96 KiB。没有额外的纹理绑定。自定义生产端仍可使用宽度 64 的图集，此时按法线取天光，使用半球镜面遮挡。引擎类和着色器资源需要一起更新。

与 Light Probe Volume 对比时，先确认烘焙数据是否分离了天空可见度。分离模式可以用同一份环境光比较实时响应。总光照模式把烘焙时的天空写进探针，调节当前环境强度不能重算那部分。建议固定相机、方向光、曝光和天空源，再关闭实时天光对照。

用 `./gradlew.bat :jme3-examples:sdfGiVulkanSmoke -PsdfgiWall=true '-Psdfgi.width=1600' '-Psdfgi.height=900'` 检查厚 0.16、探针间距 1 的隔断。左侧为红色发光板。采样同一白色平板两侧的线性红通道，OpenGL 从 122.02 / 7.53 改善至 122.37 / 2.10，Vulkan 改后 122.37 / 2.10。遮挡侧仍有约 1.7% 的残留，不能推断所有资产都不会漏光。

## 2026-12-16 运行时体素和近景选择验收

仅测试 1600×900 窗口或离屏目标。Windows，RTX 5080，Vulkan，TiledDeferredGPU，Sponza 262267 三角形、618 张卡片，默认 256 探针/帧、64 射线/探针。引擎独立启动，未运行完整 SDK。测试时使用本机项目加载所需的 Minie 原生库。每段预热 600 帧、采样 1200 帧，按关、开、开、关顺序。相机沿 X 轴正弦移动，振幅 6，周期 600 帧。表中 GPU 为整帧离屏计时，提交和 FPS 另测自普通窗口。Windows 呈现未单独拆出，关态两段波动较大，不把 FPS 差全算作渲染成本。

|场景与场来源|开启两段 GPU 中位数 ms|GPU P99 ms|窗口提交中位数 ms|窗口 FPS，关 / 开 / 开 / 关|
|---|---|---|---|---|
|CPU 三级、距离矩|0.797 / 0.795|1.21 / 1.34|0.552 / 0.583|1385 / 1037 / 1152 / 1929|
|GPU 近景、卡片、异步 CPU 远景、距离矩|0.798 / 0.799|1.48 / 1.54|0.535 / 0.592|1414 / 1070 / 1166 / 1816|
|同上，体素遮挡，裁剪新增切片后|0.787 / 0.834|1.71 / 1.86|0.531 / 0.573|1366 / 1143 / 1172 / 1861|

最后一行的关闭 GPU 中位数为 0.437 / 0.450 ms。开启约多 0.37 ms。单轴滚动裁剪前体素方案 P99 为 2.48 / 2.61 ms。数据未覆盖启动、巨量流送、完整游戏或其他显卡。GPU 模式可避免近景 CPU 合并，仍需网格快照和运行时重建。此场景没有证明 GPU 近景更快。

独立对照固定为 GPU 近景、六向卡片、异步 CPU 远景和距离矩，以开启两段 GPU 中位数的均值比较。旧的六格近景射线加一格过渡为 0.767 ms。只改成两格过渡为 0.776 ms。只加长近景为 0.825 ms。两项一起为 0.830 ms，复测 0.833 ms。过渡加宽的耗时接近跨进程波动。新射线长度为各级间距的六倍与基础间距的十二倍两者取大，距离矩仍截断在本级六格。近两级可命中同一面远墙。最后一级的覆盖淡出仍为一格。

本地 Godot 的 `shaders/environment/gi.glsl` 在两个间距内做相邻级平滑混合。`sdfgi_integrate.glsl` 将射线起点按方向偏移，追踪到当前级边界后继续下一层。`sdfgi_direct_light.glsl` 的动态处理阶段还会采样探针做间接光反馈，环境默认反馈系数 0.5。jME 复用本探针已有命中，扣除自发光后估算局部漫反射回光，按平均反射率和未见天空的比例限制其系数，上限 0.5。每条射线仍只执行一次主追踪，不额外采样相邻探针历史。这种低频近似可能增强彩墙附近的染色。

验证脚本默认用 RGBA16F 目标，读回浮点后再编码 sRGB。数值断言仍用线性 RGB8。彩墙对照图 `indirect-linear8.png` 和 `indirect.png` 来自同一帧。早期量化对照在地板选区仅 23 个红通道值，浮点路径有 74 个。未使用自动曝光或色调映射。游戏和 SDK 默认输出目标未改。

```powershell
./gradlew.bat :jme3-examples:sdfGiVulkanSmoke '-Psdfgi.width=1600' '-Psdfgi.height=900' '-Psdfgi.gpuDistanceField=true' '-Psdfgi.asyncFarField=true' '-Psdfgi.voxelOcclusion=true' '-Psdfgi.cells=true' '-Psdfgi.sdfShadows=true' -PsdfgiHalf=true
```

GPU 近景配合六向卡片时，薄墙对照的亮侧与暗侧线性红通道在 Vulkan 上为 122.18 / 3.23（距离矩）和 122.86 / 1.36（体素），残留约 2.64% 和 1.11%。OpenGL 为 122.16 / 3.23 和 123.15 / 1.36。两种路径均有残留。无卡片模式保留了常量材质的反弹和自发光，但薄片间互相遮挡、墙脚和纹理细节仍可能失真。

这条命令依次跑 OpenGL 和 Vulkan。检查亮灯、关灯、传送、体素滚动后回到原位、Forward 半透明和关闭还原。用 `-PsdfgiWall=true` 切到 0.16 厚度的发光隔断场景，分别开关体素遮挡。用 `'-Psdfgi.surfaceCards=false' '-Psdfgi.farField=false' '-Psdfgi.unbaked=true'` 测试无烘焙输入。

## 1600×900 窗口验收，Forward 与延迟接收（距离矩调整前）

RTX 5080，驱动 621.01，Vulkan，Sponza 中庭 262267 三角形，618 张卡片，三级探针，每帧 256 个探针，每个 64 条射线。无垂直同步，无 MSAA。按关、开、开、关顺序测试。首轮短预热关闭段波动大，普通窗口复测每段预热 2400 帧、采集 3600 帧。GPU 时间来自另一组同分辨率离屏测试，每段预热 600 帧、采集 1200 帧。

| 渲染路径 | 应用 FPS 关 / 开 / 开 / 关 | 窗口提交中位数 ms | 离屏 GPU 中位数 ms | 开启增量 ms |
|---|---|---|---|---|
| TiledDeferredGPU | 1870 / 1237 / 1232 / 2037 | 0.289 / 0.598 / 0.605 / 0.276 | 0.440 / 0.766 / 0.777 / 0.450 | 0.327 |
| Forward | 1896 / 1274 / 1273 / 1981 | 0.234 / 0.517 / 0.520 / 0.235 | 0.213 / 0.725 / 0.740 / 0.248 | 0.502 |

应用 FPS 包含呈现等待，Vulkan 未独立拆出 Present。GPU 增量取开启两段和关闭两段的中位数均值之差。数值仅适用于这台机器的稳态场景。Forward 全分辨率着色和重叠片元存在额外成本，不能保证开启后帧率不变。

两后端通过彩墙、灯光、传送、地形流送和开关恢复检查。两块 50% 透明面板均接收到间接光，纯 Forward 和混合队列的覆盖图一致。独立 AWT 预览中，约 56 单位宽的 Lighting 房间在外部机位、间距 4 下，Vulkan 两条路径关闭恢复后均有 0 个变化像素。项目本身未改。另一份 Sponza 场景的相同机位用 16 倍诊断增益对照，修正半格内的方向偏好后，地板圆斑中心区域线性 RGB8 均值由 0 变为 1.32，两张可见性图和两张覆盖图各自逐字节一致。该对照只定位局部圆斑，走廊整体偏暗仍需独立验证。

## 早期延迟路径验收记录（加入 Forward 前）

Windows、RTX 5080、驱动 621.01、JDK 25、TiledDeferredGPU、SDR、无 MSAA、关闭垂直同步与限帧。使用本机 TestGame 的 Sponza J3O，262267 个三角形，1 个烘焙根，618 张卡片。静止镜头在中庭，单方向光。配置同上，预热后 12288 个探针均已调度，0 缺卡，0 候选溢出。应用每阶段预热 600 帧、计时 1200 帧。原版对照使用改动前保留的 `15c188672aff` core 和 plugins 二进制及同一基准入口。项目关闭对照在独立新进程中无自动状态，开关测试另用关、开、开、关四段。

### 2560×1440 全屏窗口

FPS 取应用循环总耗时，含窗口呈现等待。提交区间从 simpleUpdate 采样点到 simpleRender，含引擎工作和驱动等待。下表均为毫秒。双数值保留两段的结果。

| 路径 | 应用 FPS | 整帧中位数 | P95 | 提交区间中位数 |
|---|---:|---:|---:|---:|
| Vulkan 原版 | 1031.72 | 0.922 | 1.300 | 0.715 |
| Vulkan 项目关闭 | 1025.44 | 0.920 | 1.342 | 0.719 |
| Vulkan 开关测试的关闭段 | 1017.91 / 1064.90 | 0.925 / 0.923 | 1.358 / 1.153 | 0.724 / 0.751 |
| Vulkan 全分辨率 | 736.75 / 767.27 | 1.329 / 1.270 | 1.690 / 1.653 | 1.116 / 1.037 |
| Vulkan 半分辨率 | 712.38 / 739.81 | 1.373 / 1.322 | 1.771 / 1.694 | 1.147 / 1.111 |
| Vulkan 移动关闭 | 1100.92 / 1144.73 | 0.884 / 0.900 | 1.317 / 1.124 | 0.637 / 0.720 |
| Vulkan 移动开启 | 765.86 / 762.23 | 1.279 / 1.294 | 1.760 / 1.811 | 1.055 / 1.083 |
| OpenGL 原版 | 1014.30 | 0.955 | 1.230 | 0.898 |
| OpenGL 项目关闭 | 1014.83 | 0.957 | 1.236 | 0.899 |
| OpenGL 开关测试的关闭段 | 1012.99 / 998.26 | 0.955 / 0.981 | 1.254 / 1.126 | 0.898 / 0.935 |
| OpenGL 全分辨率 | 661.34 / 661.07 | 1.472 / 1.469 | 1.873 / 1.832 | 1.413 / 1.417 |

OpenGL 窗口使用 LwjglFrameTiming。项目关闭时最终 blit / swap 中位数 0.0059 / 0.0327 ms，开启时两段分别为 0.0061 / 0.0344 和 0.0050 / 0.0323 ms。Vulkan 现有接口没有独立 Present 分段。应用 FPS 不能代表显示器物理刷新率。启动关闭的两组差值为 −6.28 和 +0.53 FPS。运行中切回关闭后 OpenGL 一段比原版低 16.04 FPS，不能保证所有轮次均在 10 FPS 内。首帧编译、冷加载及传送尖峰不在稳态统计内。

### 独立离屏 GPU 时间戳

按原顺序记录中位数，单位 ms。4K 为预热 300 帧、测量 600 帧。分段时间不可与窗口提交时间相加。

| 后端与分辨率 | 关闭 | 开启 | 开启 | 关闭 | 两段均值差 |
|---|---:|---:|---:|---:|---:|
| Vulkan 2560×1440 | 0.8541 | 1.2865 | 1.2854 | 0.8685 | +0.425 |
| OpenGL 2560×1440 | 0.8228 | 1.3151 | 1.3154 | 0.8230 | +0.492 |
| Vulkan 3840×2160 | 1.6501 | 2.3390 | 2.3220 | 1.6498 | +0.681 |

### 画面与兼容性

- 640×360 离屏读回。Sponza 原版、新版关闭和开后再关的 RGB 逐像素一致。两后端对应 6 张 PNG 的 SHA-256 均为 `58702707114D640A884417798D59EE556230C1C09C9CBD0A02BACF979E42E43A`。开启后的 GL / Vulkan 预览有 361 / 230400 像素存在差异，sRGB 通道平均绝对误差 0.0040 / 255，最大 13。半分辨率与全分辨率相比，两个后端的通道误差 P99 均为 2，最大 34。
- Sponza 中庭开启后，Vulkan 改变 110735 个像素，sRGB 平均通道变化 3.49 / 255。间接光主要出现在拱顶和柱廊，深处仍偏暗。单跳、单方向光、低分辨率源数据不能代表所有室内光照。
- 彩墙测试房间的中性地面在间接光模式下，红色和绿色通道均值分别约 33.60 和 3.06，关灯收敛后采样区残留为 0，数值取线性 RGB8。两后端、两种分辨率均验证调试图、关灯、传送、返回和关闭恢复。异步预算也分别运行过，Vulkan 0.16 ms 目标下观察到更新降至 207 个探针。
- 地形路径 X 依次为 −80、0、80、2048、8192、−80，两个后端的活动代理数均为 1、2、1、0、1、1。读回面板确认了红、绿、蓝和返回红色。地形测试使用静态简化代理。
- 66 项 SDF 和 47 项 core 定向单测通过。原版和新版 OpenGL 的 128 阶段烘焙探针插值输出一致，原有半分辨率探针切换测试通过。独立 SDK 设置、项目模板服务发现和 AWT/OpenGL 预览通过。没有构建或启动 SDK，完整 IDE 和 Vulkan 编辑器工作流仍待实机验证。
- 原生示例任务排除本机加载失败的可选 SaferAllocator JNI，使用 ReflectionAllocator。引擎运行时依赖和底层驱动未改动。本轮没有测试其他显卡、极端密集世界、HDR 或完整游戏的全流程帧率。
- 既有烘焙探针的 Vulkan 边界问题仍在。通过 `RgiOriginalMain` 运行原始 `TestGiProbeInterpolation`，旧版与新版都在第 14 阶段期望 102、实际 0。该进程即使断言失败也返回 0，验收需检查日志。详见[原有记录](validation/2026-12-12-probe-boundary.json)。未改动原有插值断言。
