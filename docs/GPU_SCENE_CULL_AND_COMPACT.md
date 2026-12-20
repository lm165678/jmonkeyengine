# GPU Scene · CullAndCompact 性能分析与优化计划

**2026-12-17，源码基线 `dev_feature_opt_sdfgi` / `58a07da633d8`。** 本文记录已有流程、排查方法和后续实验。
下文带复选框的工作、Profiler 子项和压力场景均为计划。本次未修改渲染代码，未运行性能测试。

## 从哪里开始排查

`GpuScene/CullAndCompact` 为主视口准备可见实例和间接绘制命令。优化目标是让相同画面下的整帧成本下降。
例如一面墙挡住几万棵树时，增加深度绘制和剔除时间有可能显著减少后续着色。相机转向无遮挡的草原时，收益可能反过来。
先记录实际接管的实例数、批次数、可见比例、三角形数和后续着色时间，再决定改哪一步。

| 观察到的现象 | 先查什么 | 优先对照 |
|---|---|---|
| 只在第一次进入、跨区或换材质时卡顿 | 全量注册次数、批次重建次数、缓冲分配、首次着色器或管线准备 | 冷启动、重复进出同一区域、仅移动相机 |
| 画面里只有少量树，剔除仍很慢 | 已驻留实例数、实际参加调度的实例数、Hi-Z 重跑次数 | 固定相机和可见树数量，增加视锥外实例 |
| 大部分实例都可见时变慢 | 矩阵写入、热门命令的原子竞争、TAA 历史读写 | 固定实例数，改变可见率与每条命令聚集的实例数 |
| 开 Hi-Z 后时间增加 | 遮挡深度、逐级归约、第二轮剔除和节省的着色量 | 同机位关闭、同帧模式、历史双阶段模式 |
| 批次很多但每批只有几个对象 | 材质、灯光、静态 GI、阴影策略和网格格式造成的拆批 | 固定总几何数，对照共享材质与大量独立材质 |
| 开命令压缩后绘制命令减少，整帧没变快 | 空命令比例、每批额外两次计算调度、后端能力 | 在相同的 MDI 和合批配置下只切换命令压缩 |

## 当前执行流程

入口在 [GpuScenePipeline.java](../jme3-core/src/main/java/com/jme3/renderer/gpuscene/GpuScenePipeline.java)
的 `appendPasses()`、`prepareQueue()`、`updateVisibility()` 和 `Batch.prepare()`。
[FrameGraph.java](../jme3-core/src/main/java/com/jme3/renderer/framegraph/FrameGraph.java) 的 Pass 计时还覆盖该阶段的资源处理、同步和回调边界。
同一视口可按多个根节点逐层安装 GPU Scene，分析同名计时项时需记录根节点数量。

```text
GpuScene/CullAndCompact
  prepareQueue
    检查启用状态、WorldSettings 的 LOD 阈值、时序状态与冻结条件
    updateVisibility
      全量注册或增量处理场景结构变化，标记脏实例
      每批 prepare(false)                     首轮筛选、LOD、实例整理、生成命令
      若启用 Hi-Z 且存在批次
        可选 prepare(true, 上帧投影)           历史辅助筛选本帧遮挡物
        有共享 DepthPrePass 时提前 submitQueue
        buildHiZ                              绘制本帧深度，再构建最大深度金字塔
        对参与遮挡查询的批次 prepare(true)     用本帧深度重新筛选并写入最终命令
    尚未提交时 submitQueue                    替换已接管的绘制包，保留回退对象
    时序启用时登记绘制包和场景历史
GpuScene/Shading                              展开实际 Forward 或延迟绘制流程
GpuScene/TemporalCommit                       时序启用时每帧提交一次历史
```

`submitQueue()` 在 CPU 上重组不透明队列。后续着色管线消费这些绘制包，具体的深度、GBuffer 和光照阶段取决于渲染路径。
正常绘制无需 CPU 读回可见实例列表。即使主相机没有看到某个物体，它仍可能向画面内投影，阴影视图必须独立判定。

### 哪些物体会进入 GPU Scene

- [ViewportPipelines](../jme3-core/src/main/java/com/jme3/renderer/pipeline/ViewportPipelines.java) 在符合条件的自动路径上开启
  Multi-Draw Indirect（MDI）、网格及材质合并，并读取世界 LOD。手动创建的管线初始关闭。用 `isActive()` 确认实际状态。
- 注册单位是 `Geometry`。一棵树若有树干和树叶两个几何体，且都符合条件，就有两个候选实例。蒙皮、Morph、透明混合、
  缺少实例化支持等对象保留原路径。兼容的 `InstancedGeometry` 整组接管，避免原绘制包和新绘制包同时出现。
- 每批最多 65,536 个实例。除材质和网格兼容性外，写入遮挡深度、是否接受遮挡查询、静态 GI 接收策略、阴影模式、
  灯光列表也会影响分批。一个间接绘制调用可包含多条命令，不能从 API 调用数推断模型数。
- 静态实例记录常驻 GPU。初次准备整批写入，后续变换变化时由 [Update.comp](../jme3-core/src/main/resources/Common/MatDefs/GpuScene/Update.comp)
  按索引更新脏记录。挂载、卸载、换父节点和材质变化可能触发重新分批，应与单纯的矩阵更新分开统计。

### Cull 如何决定画哪些实例

[Cull.comp](../jme3-core/src/main/resources/Common/MatDefs/GpuScene/Cull.comp) 每组 64 个线程。
每批先按命令数调度一次重置，将 `instanceCount` 置零并写好静态命令字段，再按实例数调度一次。后一轮按下列顺序处理。

| 步骤 | 当前判断 | 影响结果的设置 |
|---|---|---|
| 距离 | 相机到球心的距离减包围球半径，超过上限才剔除 | `setMaxDistance(0)` 默认关闭 |
| 视锥 | 先测世界包围球，有 AABB 时只复查中心位于外侧的平面 | `setFrustumCulling(true)` 默认开启 |
| 屏幕尺寸 | 以实际渲染目标像素估算保守直径。透视投影下穿过眼平面的物体不因尺寸被剔除 | `setMinPixels(0)` 默认关闭 |
| 遮挡 | 仅在开启该轮查询时比较包围体最近深度与覆盖范围内最远遮挡深度 | 受视口深度模式、管线开关、批次策略影响 |
| LOD | 按投影直径选择该网格已有的索引层级，保留实例并减少面数 | 自动路径默认阈值为 80、30、10、3 像素，场景可覆盖。手动管线空阈值使用 LOD0 |

**首轮无需 Hi-Z。** 管线的 `setOcclusionCulling` 默认关闭。视口选择 `OccludersOnly` 也能启用 Hi-Z，
显式禁用深度预处理会阻止该路径。写遮挡物和接受遮挡查询是两个独立选择，可分别用 `setOccluderFilter` 与
`setOcclusionQueryFilter` 配置。免查询的批次保留首轮结果。

**第二轮仍会扫描参与批次的输入实例。** 当前 `Batch.prepare(true)` 用 `instances.size()` 再次调度，
沿用首轮的距离、视锥、尺寸检查，在通过后执行 Hi-Z。首轮存活 3 万个实例，不代表第二轮只启动 3 万个线程。
若选择 `HISTORY_TWO_PHASE`、历史有效、尺寸匹配且没有共享深度预处理，还会对同时写入和查询遮挡的批次增加一轮历史筛选。
历史只帮助选择本帧遮挡物，最终查询仍使用本帧深度。默认模式为 `SAME_FRAME`。

独立深度路径绘制具备 `PreShadow` 技术的合格遮挡物。共享路径调用 [DepthPrePass.renderPyramid()](../jme3-core/src/main/java/com/jme3/renderer/DepthPrePass.java)。
[HiZPyramid](../jme3-core/src/main/java/com/jme3/renderer/gpuscene/HiZPyramid.java) 使用标准深度，首层 Depth24，
其余层 R32F，含首层最多 12 级。[Reduce.frag](../jme3-core/src/main/resources/Common/MatDefs/GpuScene/Reduce.frag)
逐层取 2×2 最大值，宽高向上取半。跨近裁剪面时保守保留，查询奇数尺寸时按实际覆盖的像素范围选择深度。

### 两种 Compact 要分开看

假设同一网格的同一层 LOD 有 8 个实例，A、C、F、H 可见。

```text
输入实例           [A][B][C][D][E][F][G][H]
可见性             [1][0][1][0][0][1][0][1]
命令的有效输出区   [A][C][F][H]                instanceCount = 4
```

1. **实例整理。** `Cull.comp` 对目标命令的 `instanceCount` 执行 `atomicAdd`，用返回的旧值加 `baseInstance` 得到写入位置。
   上图仅示意，线程顺序不固定。每条网格和 LOD 命令有自己的预留段，段内有效矩阵连续，各段之间可能留空。
   开启时序时当前与上一帧矩阵写到同一槽，依据原实例 ID 读取历史。新出现的实例不得沿用其他实例的运动历史。
2. **绘制命令整理。** 可选的 [Compact.comp](../jme3-core/src/main/resources/Common/MatDefs/GpuScene/Compact.comp)
   先清零绘制计数，再跳过索引数或实例数为零的命令，复制存活命令的五个字段。原命令仍保留。
   例如四条命令的实例数为 `[4, 0, 7, 0]`，压缩后只提交两条非空命令，仍绘制 11 个实例。
   默认关闭，需要 MDI、`setCommandCompaction(true)` 和 `Caps.IndirectDrawCount` 同时满足。
   `isCommandCompaction()` 只反映请求值。能力不足时保留普通 MDI，不用 CPU 回读来模拟。

两层都可能在同一帧中重复执行。每次 `prepare` 有重置和筛选两次调度，启用命令压缩再加两次。
同一批若执行首轮、历史筛选、最终查询三轮，合计可达 12 次，另算脏更新、深度归约与时序提交。
因此 Profiler 中出现 `CullAndCompact` 只能说明存在这个图阶段，无法证明命令压缩、Hi-Z 或某个对象已走 GPU 路径。

## 第一步，先让 Profiler 能回答问题

### 现在就能采集的指标

| 入口 | 含义和使用限制 |
|---|---|
| `getInstanceCount()`、`getBatchCount()` | 首次有效绘制后，在渲染线程查看已注册输入和批次规模。不能拿输入数当最终可见数 |
| `getFullRegistrationCount()`、`getBatchBuildCount()` | 记录测量窗口前后差值，定位重注册、材质变更或流送尖峰 |
| `setHiZDiagnosticsEnabled(true)`、`getHiZStatistics()` | 遮挡路径启用后取最近完成的异步样本。检查空值与 `getAgeMilliseconds()`，切换设置时等新样本 |
| `getCandidates()`、`getSurvivors()`、`getOccluded()` | 同一采样帧的首轮存活数、最终存活数与两者之差。统计包含免查询批次，单独衡量查询效率时需另列参与数 |
| `getDepthTriangles()`、`getSurvivingTriangles()` | 从命令快照估算遮挡物和最终三角形数。共享深度路径还需核实实际绘制列表，不能直接当整帧硬件计数 |
| `readVisibleCount()`、`readVisibleTriangleCount()`、`readSubmittedCommandCount()` | 验证结果用，可能同步等待 GPU。不要在逐帧 HUD 或计时区间调用。未启用命令压缩时提交数包含空命令 |

[HiZDiagnostics](../jme3-core/src/main/java/com/jme3/renderer/gpuscene/HiZDiagnostics.java)
默认关闭。常规模式预热约 250 ms，每秒最多四次，仅一份样本在途。每次采样按批次异步复制三个时点的命令，每条每次 20 字节。
外部 GPU 计时处于活动状态时会跳过新采样，冻结模式另有强制采样逻辑。建议分开跑 DetailedProfiler、Hi-Z 诊断和无诊断基线。

[HiZStatistics](../jme3-core/src/main/java/com/jme3/renderer/gpuscene/HiZStatistics.java) 的 `getTotalMilliseconds()` 只加总
历史筛选、深度预处理、金字塔归约和最后一轮批次准备。最后一项包含重复执行的基础筛选、LOD、实例写入及可能的命令压缩。
该总数不含首轮、诊断复制和正式着色。它与 FrameGraph 的父项存在重叠，不能相加。

### 建议新增的统计层级

以下名称供后续实现。第一层用固定名称包围现有循环，细项只在抽样帧采集。表格按职责分组，保留各路径实际执行顺序。

| 建议显示名 | 放置位置 | 如何解读 |
|---|---|---|
| `Registration` | `updateWorldLod`、全量注册、结构变化及脏标记 | CPU 为主，记录新增、移除、重建批次和受影响实例数 |
| `InitialCull` | 完整的首轮批次循环 | 含初次准备或增量更新、命令重置、基础剔除、LOD 和整理 |
| `HistoryCull` | 历史辅助遮挡物筛选循环 | 仅记录实际工作的帧，历史无效或跳过时标记未执行 |
| `BuildHiZ/Depth`、`BuildHiZ/Reduce` | 深度生产与 `hiz.reduce()` 两段 | 区分场景三角形成本与屏幕像素成本，注明深度是否复用 |
| `OcclusionCull` | 当前帧参与查询批次的完整重跑 | 与 `InitialCull` 比较时同时报告实例数和批次数，避免把整段差值当成单次深度读取耗时 |
| `SubmitQueue`、`TemporalRegistration` | 真实的队列重组点和时序包登记点 | CPU 侧耗时。提前提交也只计一次，图外的历史提交继续归入现有 `TemporalCommit` |
| 抽样项 `UpdateInstances`、`ResetCommands`、`CullLODAndPack`、`CommandCompact` | 在上述各轮的 `Batch.prepare()` 内定位 | 标记所属轮次。分别统计脏字节、命令槽数、实际实例调度数和非空命令数 |

- [ ] **诚实标注计时边界。** 原先建议的 `FrustumCull` 和屏幕尺寸、LOD、实例写入共享一次 dispatch。
  普通 GPU 时间戳无法在这个 dispatch 内单独计时。先比较开关和分阶段淘汰数。关闭视锥会改变下游工作量，
  因此差值只说明开关的整体影响。若要测单项代价，另设同一存活集的诊断实验，记录统计指令本身的扰动。
- [ ] **控制插桩成本。** 对照 [DetailedProfiler](../jme3-core/src/main/java/com/jme3/app/DetailedProfiler.java)。
  连续阶段可用已有打点接口，独立任务用成对的 Scope。沿用 Profiler 为空时跳过计时的约定，确保业务调度照常执行。
  关闭新增统计时不拼名称、不建回调、不分配读回对象、不发额外查询。启用时保证异常和提前退出后层级能恢复。
  独立的 Hi-Z 诊断开关另计，不能仅凭 F6 状态判断所有诊断都已关闭。
- [ ] **限制查询数量。** 分段会切换 GPU 计时任务，同名项可累加。避免每个批次、实例或金字塔层默认创建计时器。
  记录查询数、未完成样本、样本年龄和每帧统计开销。无 GPU 计时能力时标明不可用，不显示成耗时为零。
  多根、多视口的合计值保留可追溯的样本来源，父子项避免重复相加。

## 第二步，按实测瓶颈选择优化

### A. 少扫描实例，优先验证大世界和植被

- [ ] **首轮候选列表复用。** 对照当前全批次重跑。首轮另存原始实例 ID 和已选的 draw / LOD，
  第二轮用紧凑候选执行遮挡与最终写入。只减少有效线程时，要区分固定上限调度与真正按候选数间接调度。
  测量 GPU 端候选索引的额外读写、计数清零和屏障开销，不把候选数读回 CPU。
  保留完整首轮候选，历史遮挡筛选不得覆盖它。验证零候选、全可见和容量边界。
- [ ] **先剔除空间簇，再测单个实例。** [VegetationInstancedNode](../jme3-core/src/main/java/com/jme3/scene/vegetation/VegetationInstancedNode.java)
  的局部集合与世界分区大小独立。[ClusteredInstancedNode](../jme3-core/src/main/java/com/jme3/scene/instancing/ClusteredInstancedNode.java)
  已有供传统路径使用的 CPU 包围层级，GPU Scene 接管后绕过该层级。先统计每个批次跨越多少空间区域，
  再评估按簇保存保守包围盒和成员索引，避免为每棵树或每个世界格子强制拆批。
- [ ] **防止漏画。** 边界要覆盖树叶最大风动、材质顶点位移和跨区物体。移动、缩放、重挂、装卸区块后及时更新簇。
  对没有可靠位移范围、刚加载或层级过期的实例，先走现有逐实例路径。碰撞、编辑器拾取、稳定实例 ID 和阴影保持独立。

### B. 减少带宽、原子竞争和批次开销

- [ ] **测量布局。** 当前每个输入记录 20 个 float，增量记录 21 个 float，当前可见矩阵占 64 字节。
  对照 [MeshDrawPlan](../jme3-core/src/main/java/com/jme3/renderer/gpuscene/MeshDrawPlan.java) 的分段容量，
  输出槽数为各网格实例数乘各自实际 LOD 数后求和。时序启用时再加一份等容量的上一帧矩阵和每个输入 80 字节的历史。
  例如 10 万个几何实例都有 5 级，当前矩阵区约 30.52 MiB，前后帧合计约 61.04 MiB。分配容量与每帧实际写入量分别统计。
- [ ] **比较分离包围体与矩阵。** 试验先读小型包围体记录，通过筛选才读矩阵，记录额外绑定、对齐和缓存命中。
  当前 AABB 半尺寸已复用仿射矩阵空位，输出实例属性以及 [TemporalCommit.comp](../jme3-core/src/main/resources/Common/MatDefs/GpuScene/TemporalCommit.comp)
  写历史时都要恢复仿射行。优先保持现有材质实例属性布局。
- [ ] **测量热门命令。** 全部实例写同一条 draw 命令时，比较逐实例原子加与工作组内按目标命令归并、批量申请槽位。
  对照大量小命令和不同 LOD 混杂的情况，统计共享内存、同步和额外扫描成本。不同 draw 不能共用计数，保留通用回退路径。
- [ ] **分开处理空指令和小批次。** 测试不同命令长度、空命令比例和 MDI 组合。短列表可能不值得再调度两次。
  记录空命令减少量和真实绘制耗时，不能为动态决策逐帧同步取回计数。检查材质和灯光变化是否导致意外拆批。
- [ ] **先量 CPU 分配。** 观察变化实例数量波动时 `updateRecords` 重分配、回退队列及 TAA 绘制包临时列表，
  结合注册计数和 GC 记录判断是否值得复用缓冲。若改为预留容量，上传和调度只消费有效区，避免读旧数据。

### C. 降低 Hi-Z 和同步的净成本

- [ ] 先只让墙体、大型建筑等可靠遮挡物写入深度，分别测密集树冠、镂空叶片和空旷地表。
  叶片深度技术必须匹配实际 alpha discard、双面和风动，避免用整张叶片四边形错误遮挡后景。
  保持最终画面和消失距离不变。单独评估“写遮挡深度”和“被查询”两种策略。
- [ ] 接续[渲染路线图](../RENDERING_QUALITY_ROADMAP.md)中 2026-12-12 的 Hi-Z Compute 构建与异步计算待办。
  先对照逐级片元归约与 Compute，再评估跨队列重叠。核对奇数宽高、1 像素边界、物理分辨率变化及历史失效。
  同帧深度生产、金字塔、查询、间接绘制有依赖，独立计算队列的收益需扣除等待和所有权转移。
- [ ] 记录各批次更新、命令写入、实例属性和历史读写的屏障。若合并屏障，逐一证明存储缓冲、间接命令、顶点读取均可见。
  不能让 `Compact.comp` 读到未完成的计数，也不能在历史预筛时提前更新最终可见标志。保留原路径用于回归和回退。

## 第三步，回归和验收

### 用现有示例建立基线

在引擎根目录用 PowerShell 按需运行。任务定义见 [jme3-examples/build.gradle](../jme3-examples/build.gradle)。
先跑核心测试，再在有桌面 OpenGL 4.3 的机器上运行图形示例。部分大规模示例的 JVM 最大堆为 8 GiB。
验证命令压缩加速路径时还要确认设备提供 `IndirectDrawCount`。以下是后续复测命令，本次未执行。

```powershell
.\gradlew.bat :jme3-core:test --tests 'com.jme3.renderer.gpuscene.*'
.\gradlew.bat :jme3-examples:gpuSettingsCheck :jme3-examples:gpuHiZSmoke :jme3-examples:gpuHiZCompactSmoke
.\gradlew.bat :jme3-examples:gpuStreamingCheck :jme3-examples:gpuInstancedNodeCheck :jme3-examples:temporalAASmoke
.\gradlew.bat :jme3-examples:gpuCompactCheck -PgpuInstances=100000 -PgpuMeasureFrames=180
.\gradlew.bat :jme3-examples:gpuCompactFallbackCheck
.\gradlew.bat :jme3-examples:gpuDrivenPerformanceCheck -PgpuInstances=100000 -PgpuMoving=1000 -PgpuMeasureFrames=600
```

- `gpuSettingsCheck` 覆盖 AABB 和世界 LOD。两项 Hi-Z 测试分别检查基础路径及命令压缩组合。
  `gpuCompactFallbackCheck` 屏蔽间接绘制计数能力，需验证画面和实例数一致，同时确认实际回退。
- `gpuStreamingCheck` 检查场景树的增量挂载和变化，磁盘流送另测。实例节点与 TAA 示例检查接管和时序历史。
  这些测试仅覆盖现有行为，后续优化需要为候选 ID、工作组归并和簇边界分别补充用例。
- [TestGpuDrivenPerformance](../jme3-examples/src/main/java/jme3test/gpuDrivenRendering/TestGpuDrivenPerformance.java)
  按模型根节点计数。上例预热 60 帧，再分别测 600 帧静止和 600 帧移动。连续 `simpleRender` 的间隔反映运行节奏，
  需要另外采集 GPU 时间戳才能归因到具体阶段。默认未启用 Hi-Z。可另跑 `-PgpuProfile` 获取 CPU 和 GC 的 JFR 记录。

交互检查运行 `.\gradlew.bat :jme3-examples:gpuHiZ`，入口见
[TestHiZOcclusion](../jme3-examples/src/main/java/jme3test/gpuDrivenRendering/TestHiZOcclusion.java)。
固定相机，先用 `H` 对照整个 Hi-Z 路径，再用 `Q` 只切换模型查询，保留金字塔构建。用 `B` 切换墙体写入深度，
`O` 移走或恢复墙体，`T` 比较同帧和历史双阶段。用 `V` 和 PageUp / PageDown 查看各层深度。
这里的 F6 控制 Hi-Z 诊断。`F` 会冻结可见性和变换，仅用于检查，正式采样前解除冻结。

### 按风险选测试场景

| 组合 | 必须检查的结果 |
|---|---|
| 空场景、零存活、全部存活，63 / 64 / 65 和 65,535 / 65,536 / 65,537 个同类几何体 | 工作组尾部、分批、计数清零、输出容量和间接命令边界正确。上一帧全可见后本帧全不可见时无残影 |
| 开阔草原、密林、墙后密集实例、跨多个区块与多个根的植被 | 统计空间簇拒绝率、查询参与数和各轮调度规模。保持相同可见范围，检查树叶、树干、风动、阴影和跨区物体 |
| 快速转身、瞬移、移开墙体、穿越近裁剪面、窗口缩放、奇数分辨率 | 新显露物体在当前帧可见，过期历史不参与最终拒绝。检查深度层边界和相机抖动 |
| 交替改变父节点、材质、LOD、实例顺序，移除后重新加入并开启 TAA | 无重复提交、漏画、错误材质和运动矢量串用。比较稳定实例 ID 对应的当前和历史矩阵 |
| MDI 开关、命令压缩开关、无计数能力、不同深度预处理模式、Forward 和延迟路径 | 路径选择符合实际能力，每个组合与同设置基线比对。分别验证共享深度、独立深度、免查询和不写遮挡物批次 |

对等价优化，用固定输入比较每批的网格、LOD、原始实例 ID 集合、命令有效计数、三角形数和画面。
原子写入顺序可变，不能直接比较压缩后的数组顺序。若优化目标是更精确地剔除，允许少提交完全不可见的几何体，
需通过关闭该项剔除的参考画面、边界样例和连续帧检查排除漏画。冻结、同步读回、截图和逐实例核对放在正确性测试中。

### 判断是否值得合入

1. **先复现。** 固定引擎版本、场景和随机种子、相机轨迹、设备与驱动、后端、分辨率、阴影、TAA、LOD、帧率限制与 VSync。
   将首次加载、跨区卡顿和稳定帧分别记录。预热后按旧版 A、新版 B、B、A 交替运行，重复多轮。每次只改一个因素。
2. **按 Windows P0 分开计时。** 记录 CPU 场景维护与命令提交、GPU 剔除与后续着色及整帧、窗口呈现与等待。
   分开比较离屏与窗口、诊断关闭与开启。报告中位数、P95、P99 和各轮波动。CPU 与 GPU 可并行，不能简单相加。
3. **解释工作量变化。** 例如假设 100 万个几何实例经距离筛选剩 20 万，经视锥和尺寸筛选剩 10 万，
   全部参与 Hi-Z 后剩 3 万。最终存活率为 3%，查询淘汰率为 70%。这组数字仅用于说明分母。
   若 10 万中有 2 万免查询而最终仍剩 3 万，查询淘汰率应为 7 万除以 8 万，即 87.5%。分母为零时标为不适用。
4. **按整帧决定。** 对照相同画面下 GPU 整帧时间，核对新增剔除成本、节省的深度和着色工作，以及 CPU 提交和显存峰值。
   目标场景的改善应能重复并超出基线波动。低遮挡、小批次或无相应能力的设备若有明显回退，保留旧路径并限制启用范围。
   关闭新增统计后重复基线，确认没有增加计时查询、同步读回或持续分配。

已有实测可参考 [DEV_HANDOFF.md](../DEV_HANDOFF.md) 中 2026-11-27 的球体与 AABB 视锥剔除记录。
当时 TestScene6 在 RTX 5080、OpenGL 4.3、2560×1440、Forward、关闭阴影与呈现的条件下，
提交三角形从 137,731 降到 61,519，固定机位的画面哈希相同。两轮 GPU `CullAndCompact` 中位数从
0.1516–0.1517 ms 变为 0.1520–0.1522 ms，整帧耗时区间重叠。该记录证明当时减少了多余提交，不能据此推算窗口 FPS。

### 每轮实验留档模板

```text
日期 / 提交 / 设备与驱动 / 后端 / 渲染路径 / 分辨率 / 呈现模式
场景 / 相机轨迹 / 总帧数与预热 / 变更项 / 实际生效能力 / 诊断状态
模型根数 / 几何实例数 / 批次数 / 重注册与重建次数 / 脏实例数与上传字节
各轮输入数与实际调度组数 / 首轮存活 / 查询参与 / 遮挡淘汰 / 最终存活 / 各 LOD 数量
命令槽数 / 非空命令数 / 实际提交命令数 / 深度与最终三角形 / 显存峰值
CPU 提交 / GPU 各项与整帧 / 呈现等待 / 帧间隔（分别填中位数、P95、P99，单位 ms）
可见集合与画面对照 / 失败用例 / 适用范围 / 回退开关 / 是否保留改动
```
