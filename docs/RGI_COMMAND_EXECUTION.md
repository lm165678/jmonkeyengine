# RGI 命令执行分离：阶段、用法与验收状态

## 2026-12-07：交错复测、移动相机和关闭雾对照

同一最终二进制完成36次无插桩运行，3237项类文件/场景/启动参数哈希前后不变。
640×360离屏，RGIThread关闭，VK早期缓存开启，2个原生工作线程、batch512。
Scene6预热8000帧后测10000帧，3200Draw预热4000帧后测3000帧；移动振幅0.125。
每项每后端四次交错运行，按总帧数/总耗时汇总：

| 条件 | GL FPS | VK FPS | VK−GL总帧时间 |
|---|---:|---:|---:|
| Scene6 Forward静态 | 1014.85 | 781.35 | +0.294ms |
| Scene6 Forward移动 | 994.34 | 751.27 | +0.325ms |
| Scene6 TiledGPU静态 | 638.99 | 582.43 | +0.152ms |
| 3200Draw移动 | 320.17 | 403.20 | −0.643ms |

此前Scene6约740/740FPS不能作为稳定达标证明。当前GL高帧率可复现；不能仅凭后台
状态解释所有跨轮差异。静态Forward平均应用回调GL/VK为0.981602/1.234179ms，
回调外间隔0.003768/0.045653ms。移动为1.001848/1.285722ms与0.003844/0.045352ms。
GPU时间戳区间与CPU重叠且可包含空闲；本次没有测窗口呈现。

3200Draw所有RGBA捕获与GL逐字节一致。Scene6关闭体积雾后仍有6716/6968个RGB像素
不同(Forward/TiledGPU)，不能把剩余差异全归因于雾。两个后端关闭雾都确实改变画面。
另行完成四次CPU分项采样：稳定期PSO创建/描述符分配及更新均为0；缓存依赖检查、
序列重放与API调用仍有成本。插桩会改变性能，不能把插桩FPS用于验收或强行凑总差值。
详见[完整数据](validation/2026-12-07-rgi-system-retest.json)。

缓存当前按依赖有效性复用CPU Draw序列，不是跨帧复用整帧VkCommandBuffer。
普通自定义.j3md/GLSL没有文件名白名单；未知Java绘制回调需声明TechniqueDrawCache。
默认不开启早期缓存；原始Buffer/图像写入/bindless/透明雾/未跟踪子类仍可回退。
材质、自动参数与视图参数在CPU上分开选择，但数值仍共用每Draw的打包块；完整的
View/Material/Object频率分层尚未实现。现有WVP输入不能直接变为一次全局更新。

阶段4仍未完成全部案例、窗口、RGIThread和严格画质验收。阶段5只有运行期PSO复用，
没有完整收集/清单/预算预热/持久化驱动缓存。阶段6已有原生分批录制和短Pass回退，
完整Draw列表与准备工作并行改造仍按用户要求后置。UE4/Godot常规后端也重新录制
原生命令，不能把跨帧原生命令重放当作成熟引擎普遍必需的性能前提。

## 2026-12-07：Scene6 提交与重复上传优化

完整序列命中后不再重复分类材质能力；自动参数和视图全局参数的位置在捕获时确定。
相邻顶点流合并绑定，Scene6 的原生顶点绑定从每帧388次降到97次。
仅合并绑定和参数选择没有稳定的总FPS收益，相关失败/无收益数据保留；
再移除重复能力分类后的同轮长测为GL999.28、改前VK715.51、改后VK752.98FPS。
详见 `validation/2026-12-07-rgi-scene6-retained-cost.json`，不能跨轮混用最高帧率。

Vulkan 导入的 CPU 缓冲新增有界内容记录：每个最多256KiB、每设备总计8MiB。
收到更新通知后，只在字节相同且GPU没有写过时跳过上传；GPU可写SSBO使用即失效，
局部上传只恢复对应范围的有效性。超预算/大缓冲走原路径；调用方仍须正常通知更新。
没有新开关、没有冻结灯光或修改shader。Scene6上传19→7、屏障98→74、Pass38→36。
对应长测GL750.36、改前VK730.05、改后VK771.39FPS，但GL跨轮降低且部分VK重复波动，
此结果不能替代稳定性能验收。所有新VK图像与旧VK一致，Scene6既有GL差异仍未解决。

曾尝试在内联回放额外缓存绑定状态，145项单测和64帧混合Pass画面回归通过，
但同轮FPS从766.74降到741.14，故已撤除该过滤层及其两个辅助测试，保留失败数据。
已改为直接使用已有原生主命令路径处理短目标，避免先编码再解码命令。
未知目标仍走命令包；目标达到配置批次阈值后保留工作线程；变大的内联Pass正常完成，
下一次使用时转为命令包。没有FrameGraph Draw列表改造，测试未构建或启动SDK。

替代方案143项Vulkan单测通过；64帧混合Pass的GL/串行/内联/并行各9个检查点完全一致，
实际派发1981个工作批次。Lighting/PBR/节点/环境/自定义材质均与对应旧VK一致，
已有GL舍入差异继续记为未通过。最终12次交错长测：Scene6 GL727.16、改前VK738.67、
改后VK767.74FPS；3200移动 GL284.65、改前383.14、改后381.05FPS。
本轮“改前”已含重复上传优化，不包含撤除的状态过滤实验。Scene6重复波动较大，
不能据此宣布稳定性能或完整后端验收；3200图像与GL完全一致，Scene6既有差异保持不变。
见[提交优化与失败实验记录](validation/2026-12-07-rgi-native-submission-optimization.json)。
Deferred/TiledCPU/TiledGPU另完成18次交错对照：GL553.30/537.44/508.32FPS，
改前VK542.45/525.22/530.36，改后VK550.29/549.81/545.50；这里改前为重复上传优化之前。
三条路径VK前后图像完全一致，与GL的既有24608通道字节差异仍在。
Deferred仍低于GL约3FPS，TiledGPU的GL两次波动明显，继续保留未验收状态。
见[其他路径回归](validation/2026-12-07-rgi-native-optimization-paths.json)。

## 2026-12-07：附件屏障合批与最终配对检查

同一目标转换位置的独立颜色附件屏障合批，逐图像访问权限、布局和子资源范围不变；
深度继续在beginPass准备。最初只改beginPass没有减少调用，相关结果保留；
接入实际RGITransitionResource入口后，TiledGPU屏障89→85，Forward仍74。
没有跨工作延迟屏障，也没有shader/光照算法修改。

143项Vulkan单测、64帧混合录制及材质动态变化回归通过；帧缓冲复制/目标选择/
主目标覆盖/清屏顺序分别5/9/3/3项与GL和CPU预期一致。
最终12次交错长测，8000预热/10000采样、640×360离屏、关闭RGIThread、2录制线程：

| 路径 | OpenGL FPS | 合批前 Vulkan | 合批后 Vulkan |
| --- | ---: | ---: | ---: |
| Forward | 740.174 | 721.794 | 740.534 |
| Tiled Deferred GPU | 564.267 | 598.966 | 597.020 |

合批本身尚未证明稳定总FPS收益，TiledGPU反而低1.946FPS，仍在本轮波动范围。
Forward没有减少屏障，不能把其帧率变化归因于屏障数量。保留等价合批和较少的MRT调用，
不宣称它独立提升FPS。最终两组汇总达到GL，但Forward仅领先0.360FPS，
且已有23928/24608通道字节差异仍在，完整性能/画质验收未完成。
见[最终配对与调用计数](validation/2026-12-07-rgi-attachment-barriers.json)。

## 2026-12-07：完整材质 Draw 序列与自定义回调依赖

Lighting/PBR 的后 shader 选择缓存已扩展到完整、有序的 Draw 序列，
包含多光照批次。矩阵独立更新，光源输入变化重建；阴影/GI视图参数继续调用
原绑定方法。没有修改 authored shader、PBR/Lightmap/Probe/EnvironmentLight 算法。
普通自定义 .j3md/shader 没有文件名白名单；自定义 Java TechniqueDefLogic 可通过
`TechniqueDef.setDrawCachePolicy(TechniqueDrawCache)` 声明额外输入版本。
回调必须满足只准备/绘制当前 Geometry 的约束，不能有场景副作用、原生调用、
清屏/计算写入或改写自动参数。未知回调照常执行，不能仅凭 Material 没变跳过。

继续使用 `jme.vulkan.retainedGeometry=true` 启用早期缓存。新增诊断属性
`jme.vulkan.retainedMaterialDraws=false` 可在重建设备后关闭完整材质序列、
保留上一版稳定材质输入缓存；默认 true，且仅在早期缓存开启时生效。
bindless、透明雾、原始 Buffer 参数和有写入风险的资源仍走普通路径，
不能把该实现宣称为所有自定义命令或完整 Vulkan 后端已验收。

Shader Nodes 也已接入 shader 选择后的完整记录。节点声明中的光照 WorldParameters
保留光照回调写入的值，不作为相机自动参数清空。Unshaded/Lighting 节点分别覆盖方向光
与聚光灯两组，每组普通VK/缓存串行/缓存并行各48帧，均与GL逐字节一致；实际112工作批次。
测试中的独立VK Renderer必须同步GL的纹理线性化设置，否则SRGB编译宏不同，不能比较画质。
五个材质/缓存夹具已修正这一点并重跑。应用级Scene6原本已同步Gamma，其既有差异仍未解决。
PBRLightingNodes素材自身存在Math_saturate未定义的普通GL编译错误，未改shader，单独保留待办。

`TestRGIRetainedLighting` 分别验证 SinglePass/MultiPass/StaticPass 加 PBR：
每组72帧均重复绘制，完整缓存与同版普通VK一致，实际完整序列命中已断言。
GL/VK 既有单通道差1仍作为失败保留：SinglePass/StaticPass各两帧，
MultiPass四帧；另测环境光/Probe时三帧。各缓存版本均与对应普通VK一致。
`TestRGIRetainedCustom` 验证外部参数版本、物体移动、两次Draw、策略撤销/恢复，
串行及2线程配置各24帧输出与GL一致。小夹具不代表真实工作线程使用率。
环境光/Probe独立用batch1实际派发384批次、2工作线程，72帧与普通VK一致。
现有材质/阴影采样/存储纹理套件通过，后续节点接入后139项Vulkan单测、14项材质解析测试通过。
Scene6完成14次矩阵中的对应对照：GL910.39、输入缓存667.95、完整序列串行697.53、
完整序列默认2线程677.81 FPS。4000帧预热、3000帧采样；VK画面不变，
与GL既有23928通道字节差异仍未解决，性能仍未通过验收。

另一个已完成的短Pass改动：没有实际派发工作批次时直接录入主命令缓冲，
实际派发后仍按顺序执行secondary。12次对照：Scene6 GL926.66、改前VK559.47、
改后VK646.51 FPS；3200移动 GL321.96、改前374.34、改后388.50。
各VK改前/改后画面一致，3200与GL一致；Scene6既有GL差异未解决。
此前同配置3200曾测GL334.54/VK425.89，不能把本轮374→389解释为超过历史426，
也不能仅凭GL同时降低就把全部差距归因于机器。

后续定位到简单材质已有完整Draw却仍保存另一份材质输入快照。移除重复记录后，
独立保存旧二进制进行6次交错A/B：GL325.18、改前VK384.83、改后VK436.24 FPS。
改后两次为426.16/446.81，全部六次画面逐字节一致。相机振幅0.125，默认2线程，
4000帧预热、3000帧采样；3200次捕获、22502400次复用，无重复材质捕获。
因此400多帧可以复现，426→389不是纯粹的机器波动。该结果仅代表此样本。
数据：[完整序列验证](validation/2026-12-07-rgi-complete-material-sequences.json)、
[重复缓存修复A/B](validation/2026-12-07-rgi-simple-record-dedup.json)。

节点接入后的当前代码最后复核：GL333.86、VK427.70 FPS，VK两次427.59/427.81，
四份画面全部一致。与上述A/B采用相同3200移动场景、0.125振幅、默认2线程及预热配置。
见[当前代码FPS复核](validation/2026-12-07-rgi-retained-final-fps.json)和
[统一Gamma后的缓存回归](validation/2026-12-07-rgi-gamma-aligned-caches.json)。

## 2026-12-07：默认两个录制线程与后置的进阶改造

`jme.vulkan.recordingThreads` 默认2，范围0～8；0关闭并行录制，删除属性恢复2。
`jme.vulkan.recordingBatchDraws` 默认512，范围1～4096。均在创建设备前配置，
更改后重建设备；与RGIThread独立。短尾批次在设备线程录制，执行顺序不变。
用户最新决定不再强制串行VK快于GL，重点验收默认并行路径；保留串行诊断与画面回归。

省略这两个属性的独立复测：GL334.54FPS，VK425.89FPS；各两次，四次画面逐字节一致。
条件为3200 Draw、移动振幅0.125、640×360 Forward离屏、预热4000帧、统计3000帧、
早期缓存开启、RGIThread关闭。仅代表此样本，不等于Scene6或完整后端通过。
串行/默认2/显式4线程另通过64帧动态参数与绘制顺序回归，36份读回一致。

按用户要求，FrameGraph预先生成各Pass实例Draw列表、自动分块及工作线程动态准备
加入根目录`代办.md`，作为后续进阶优化，当前阶段不实施。
当前继续扩展Lighting/PBR的稳定材质输入缓存，保留动态光照及既有shader算法。

## 2026-12-07：统一配置复测、Scene6 诊断与独立动态参数

历史记录核实：3200 Draw 的 OpenGL 确实曾测得约306～342 FPS。第一轮早期缓存
测试的移动振幅用了0.6，历史用0.125，配置没有统一；这不能用来比较跨轮改进。
历史静止相机也出现过约284 FPS，因此不能把全部差异归因于相机振幅。

统一为0.125后，12次交错对照保持640×360、Forward离屏、3200个独立 Draw，
每次预热4000帧、统计3000帧，RGIThread/并行录制/GPUScene关闭：

| 相机 | GL普通 | VK晚期缓存 | VK早期＋晚期缓存 |
| --- | ---: | ---: | ---: |
| 静止 | 338.55 FPS / 2.954 ms | 275.04 / 3.636 | 417.94 / 2.393 |
| 移动，振幅0.125 | 335.02 FPS / 2.985 ms | 229.93 / 4.349 | 299.79 / 3.336 |

12次输出均逐字节一致。移动时仍低35.23 FPS，未通过性能验收。
这组数据在后续纹理失效修复、独立动态参数改动之前，不能混作新版本结果。

Scene6单独按相同4000帧预热、3000帧采样测量：GL947.27 FPS，普通VK622.43，
晚期缓存559.49，早期缓存621.04。其VK画面与GL仍有23928个通道字节不同，
各后端画面分别与此前自己的历史输出完全相同，差异早于本轮早期缓存改造。
命中为零的诊断分为两项：63个PBR物体尚未接入；天空自身依赖检查通过，
但被其他纹理更新触发的全局版本变化反复作废。后者已修复为逐引用原生图像验证，
删除/替换引用图像仍回退。Scene6复测有7030次早期命中，不再为零，PBR仍回退。
复测机器波动明显，不能据此宣称性能改善或完整画面通过。

当前进一步将自动矩阵等Uniform对象改为每条Draw私有，避免共享Shader中的另一物体
使版本反复变化。RenderManager仍在所属线程更新动态值；稳定材质字节保持原值。
GPU参数依然按完成状态复用，禁止覆盖在途存储。默认开关与回退不变，无需新增应用API。
128项Vulkan单测、48帧动态修改和已有材质套件通过。12次独立A/B画面全部一致：

| 相机 | GL普通 | VK独立动态参数改动前 | VK改动后 |
| --- | ---: | ---: | ---: |
| 静止 | 309.52 FPS | 375.79 FPS | 502.03 FPS |
| 移动，振幅0.125 | 330.48 FPS | 294.04 FPS | 294.78 FPS |

静止有收益，但移动组没有证实性能改善，仍未达标。各组重复值及全部日志见
[本轮验证数据](validation/2026-12-07-rgi-retained-geometry.json)。测试使用独立保存的
改动前Vulkan类文件，期间已验证当前编译产物没有变化；不以开关模拟旧版本。
Lighting/PBR的早期缓存是下一项实现范围，不应简单移除保护条件或冻结动态光照。

## 2026-12-07：普通渲染流程中的早期 Draw 缓存

新增实验选项 `-Djme.vulkan.retainedGeometry=true`，默认关闭，在创建设备前设置。
它会同时开启原有 `preparedDraws` 缓存，并在 `Material.render` 之前尝试复用记录。
与 RGIThread、Vulkan 工作线程录制分别控制。恢复普通 Vulkan 准备时，将
`retainedGeometry` 和 `preparedDraws` 都设为 false，再创建新设备/重启应用。
尚未添加 SDK 界面开关；本次没有构建或启动 SDK。

首批支持标准 Geometry、Material 和 DefaultTechniqueDefLogic 直接绘制。
记录保留 Shader/PSO、材质绑定和顶点输入，自动矩阵独立更新；材质、覆盖参数、
渲染状态、网格、资源或目标变化时失效。旧 API 允许直接修改的颜色/数组仍做必要比较。
纹理被 GPU 写入后的布局/mip 依赖不能被缓存绕过。光照逻辑、自定义回调、shader nodes、
GI/环境/地形的视图相关变体、存储写入和原始 Buffer 材质参数走原准备流程。
这还不是所有材质的完整缓存，也不是跨帧复用原生 VkCommandBuffer。

运行 `jme3test.renderer.TestRGIRetainedGeometry` 可验证48帧动态修改：相机/物体移动、
共享 Shader 的不同颜色、直接参数修改、纹理更新/替换、网格修改、负缩放、覆盖参数、
强制材质/状态、目标重建、无关纹理上传及引用图像删除。
输出路径由 `-Drgi.retained.output=PATH` 指定。
已有 Lighting/PBR/实例/阴影材料套件继续使用原 shader 做回归。

首轮12次交错长测，640×360离屏、3200个独立 Unshaded Draw、预热4000帧、采样3000帧，
RGIThread/工作线程/GPUScene均关闭；所有 RGBA 输出逐字节一致：

| 场景 | OpenGL | Vulkan 晚期缓存 | Vulkan 早期缓存 |
| --- | ---: | ---: | ---: |
| 静态 | 283.81 FPS / 3.524 ms | 261.09 / 3.830 | 392.66 / 2.547 |
| 移动相机 | 278.71 FPS / 3.588 ms | 215.68 / 4.636 | 277.60 / 3.602 |

这是不同后端的比较，不是两个 OpenGL 版本。移动相机仍低约1.11 FPS，不能宣称
严格 Vulkan≥OpenGL 门槛已通过；Scene6及完整后端验收也未完成。GPU时间戳可能包含
提交饥饿，不能直接当作 shader 忙碌时间。证据保存在 `build/rgi-retained-geometry`。
后续基于 JFR 对依赖检查进行直接索引/比较优化，上表不包含这些后续改动。

## 2026-12-06：完整 CPU Draw 记录复用验证

用户要求先验证整个 DrawCommand 在内容不变时的收益。新增的是独立诊断原型，
不是已接入普通场景的自动缓存。`tools/rgi/VulkanFrozenDrawReplay.java` 在预热后的
第64帧捕获完整提交记录、参数绑定、目标与范围；通过已有 RenderManager filter
在 Material 准备之前重放。仍保留剔除、排序、原生资源检查与全部3200次绘制。
没有跨帧复用原生 VkCommandBuffer；也没有修改 authored shader 或光照算法。

固定640×360、Forward离屏、关闭RGIThread和并行录制，每条路径预热4000帧、
测量3000帧，按GL/普通VK/后端缓存VK/冻结VK/冻结VK/后端缓存VK/普通VK/GL交错运行。
FPS由两轮总帧数除以总时间得到，不取瞬时最高帧率。

| 路径 | 合并FPS | 平均帧时间 | 两轮FPS |
| --- | ---: | ---: | --- |
| OpenGL普通路径 | 284.526 | 3.514621ms | 266.721 / 304.878 |
| Vulkan普通路径 | 212.077 | 4.715268ms | 222.442 / 202.635 |
| Vulkan现有后端缓存 | 258.503 | 3.868428ms | 266.271 / 251.175 |
| Vulkan完整CPU记录冻结重放原型 | 1429.426 | 0.699581ms | 1461.919 / 1398.346 |

8次RGBA全部逐字节相同；每帧提交3200个对象。冻结后每轮重放22300800次Draw，
兼容层导入与提交记录重建均为零。运行中的core/Vulkan编译产物哈希未变化。
[完整数据](validation/2026-12-06-rgi-frozen-draws.json)保留各轮CPU/GPU/帧时间分位数、
像素与日志哈希。原始日志、图片、参数文件和编译产物清单在`build/rgi-frozen-draws`
及`build/rgi-execution-20261204/native-frozen-draws-*.out.log`。

诊断用法：编译`tools/rgi/RgiSceneBenchmark.java`和`tools/rgi/VulkanFrozenDrawReplay.java`
到独立工具classpath，保持引擎classpath一致；使用已有独立Draw夹具，并设置
`-Dbackend=vulkan -DrgiBypass=true -DswapBuffers=false -DgpuScene=false -Dpath=Forward
-Djme.vulkan.preparedDraws=true -DdiagnosticFrozenDraws=true -Dwarmup=4000 -Dsamples=3000`。
必须提供普通benchmark的`assetRoot`、`scene`、`output`和native路径，且相机不可运动。
删除`diagnosticFrozenDraws`恢复普通提交；再关闭`preparedDraws`测试无缓存VK。
现存复跑入口：`python build/rgi-execution-20261204/run-parallel-comparison.py
build/rgi-frozen-draws/jobs.json`，仅在没有其他GPU测量并行运行时执行。

**解释边界：**这个实验验证了前移完整CPU绘制缓存的潜力，但跳过的工作也包括
GL普通路径正在做的公共材质/变换准备；不能把全部收益算成VK后端成本。
相机、材质、资源、动画和Pass变化均没有经过生产失效验证，不能宣称Scene6或
完整Vulkan性能/画质验收通过。正式缓存需要版本失效、动态参数更新、资源持有、
多视口/多Pass隔离和自定义Technique回退，原型的反射不能进入生产热路径。

对照UE4.27源码`VulkanPipelineState.cpp:296`的参数脏位和`:307`的资源脏位，
以及`VulkanCommandBuffer.cpp:286`的重置/ONE_TIME_SUBMIT录制路径：缓存上层Draw
与逐帧重录原生命令可以同时存在。参考[Epic Mesh Drawing Pipeline](https://dev.epicgames.com/documentation/en-us/unreal-engine/mesh-drawing-pipeline-in-unreal-engine)、
[Khronos命令缓冲示例](https://docs.vulkan.org/samples/latest/samples/performance/command_buffer_usage/README.html)。
动态UBO、Descriptor复用与上传缓冲的HOST_COHERENT在当前VK后端已有实现；
不能将这些建议当成尚未采用的万能补丁。GENERAL布局、懒分配附件和并行录制
都需要对应依赖、设备和工作量条件，不能预设固定收益。

## 2026-12-06：普通绘制记录缓存已接入，性能验收未通过

启动参数 `-Djme.vulkan.preparedDraws=true` 开启普通直接绘制的持久记录，默认关闭。
`RenderManager` 自动提供 Geometry 来源；弱引用缓存按来源、program、目标和绘制序号
隔离，保留 Pipeline、资源绑定、顶点／索引输入和绘制范围。每个来源独立保留有效参数，
共享 Shader 在物体之间切换不会强制重新上传未变化的值；变化数据仍更新。
每个来源最多保留三个参数版本。参数变化时，只有 GPU 已完成该版本最后一次使用
所覆盖的全部命令，才允许重写；没有可用版本时临时分配，不覆盖在途数据、不等待 GPU。
未变化的值可以复用在途版本。完成状态沿用队列的常规观察结果，不逐 Draw 轮询 Fence。
这些可重写版本只供内部绘制记录使用，应用持有的显式绑定仍是不可变快照。
CPU 暂存与 GPU 版本独立：持续变化时共用 CPU 打包区，最多16帧内交错复查稳定性，
每次绘制仍更新当前参数；模式切换同时校验暂存区身份和版本，避免误用旧参数。
这不是原生 `VkCommandBuffer` 跨帧回放，也没有取消纹理状态和可变输入成员检查。

内部提交入口复用已验证的输入兼容关系，每次提交仍检查资源存活、目标兼容和范围。
公开显式 RGI API 保留独立校验。描述符输入相同的不同物体可共用已有键值；
纹理／Sampler／缓冲范围实际变化仍会失效。Shader 文件及既有光照算法保持不变。
不满足条件的绘制（可写资源、Hybrid、间接绘制、无来源等）仍走原路径。
缓存上限为8192条／估算CPU32MiB，并单独限制实际引用的参数页面32MiB；
共享页面只计一次，帧末修剪，在途 GPU 存储在完成后退休。重启并删除选项恢复默认路径。

原生验证入口：`jme3test.renderer.TestRGIPreparedDraws`；完整命令见类注释。
`TestRGIParallelRecording` 的 `preparedSources=true` 可覆盖缓存命中后的目标切换、
顶点缓冲删除重建及串行／并行提交。无来源的测试只证明回退行为，不能算缓存验收。

初版静态3200 Draw 的缓存开关对照约235.26／255.38FPS，仍低于GL326.00FPS。
后续分项定位到重复提交校验及动态物体的描述符键重建；修复后的另一轮对照中，
静止3200 Draw 约264.58→274.79FPS；Scene6没有确定收益，动态开销仍未通过验收。
随后定位到物体索引查询、每次绘制复制设备能力集合，以及共享程序的管线状态交替
导致准备记录失效。修复后 Scene6 一轮约665.23→679.47FPS，但移动场景收益很小，
静止3200 Draw 仍有回退；不能视为通用性能达标。当前 GPU 完成状态保护的参数版本
复用已通过117项 Vulkan 测试、155组材质及动态多次绘制逐像素对照，但性能未通过：
移动3200 Draw 约226.11→216.76FPS；静止约273.58→276.08FPS。减少分配不等于已减少
总耗时，当前仍在定位 CPU 参数准备成本，不能将这版作为性能验收完成的交付。
Scene6 与GL仍有既存像素差异，移动相机初版也有回退；不能宣布阶段四或性能验收完成。
完整测试记录及失败结果见根目录 `DEV_HANDOFF.md`。

## 初始持久化绘制设计与依赖基础（历史记录）

此阶段首先落地了资源依赖失效及可选顶点输入接入，整条 Draw 缓存当时尚未接入。
`NativeObject` 的更新监听与 `RGIResourceDependencies` 支持“资源修改时通知记录失效”；
`VertexBuffer` 布局 setter 也会通知，不触发无关的数据上传。新增纯 CPU 示例
`jme3test.renderer.TestRGIPreparedDependencies`。依赖组只判断 CPU 准备结果有效性，
不替代 GPU 资源保活，资源访问仍遵守原线程所有权。

`-Djme.vulkan.preparedVertexDependencies=true` 在设备创建时启用顶点依赖路径，
默认 `false`；重启并去掉选项即可恢复原字段检查路径。该路径已接入普通 Vulkan
顶点输入缓存，对内置缓冲跳过重复布局／内容版本检查，但继续检查可变数组成员，
自定义 `VertexBuffer` 子类保守回退。缓存淘汰、Shader 退休和设备关闭会取消监听。
测试覆盖布局修改、内容更新、导入失败、克隆、释放、数组替换和子类直接改字段。
`gradle-prepared-vertex-import.log`：核心214／Vulkan104项通过，examples 编译通过；
原生开关对照55份输出一致，155项材质对照一致，实例变更及串行／并行回归通过。
8次未插桩 A/B 的3200 Draw 约219.08／224.37FPS；Scene6关闭组波动过大，
不据此宣布性能收益。选项继续默认关闭，全部阶段的画面／性能门槛仍未通过。

用户确认材质参数、资源绑定与顶点输入分别维护版本，未变化时复用准备结果，
并要求参考 UE4 的缓存 Mesh Draw Command。普通 Material/Geometry 到 Vulkan 的
路径当时仍逐 Draw 执行准备；已有 PSO、纹理、描述符和原生绑定缓存，不等于
已经缓存了完整场景绘制命令。GPU Scene 的批次缓存及 RGIThread 命令列表另有职责。

UE4.27 在符合缓存条件的 Mesh Pass 中预建 FMeshDrawCommand，保存着色器绑定、
顶点/索引流、管线标识及绘制范围；资源/材质依赖变化时使受影响命令失效。
每帧仍需选择可见命令、处理动态数据，并向 RHI 提交。它不是自动缓存整帧原生
VkCommandBuffer，也不是允许销毁仍被缓存命令引用的资源。
参考：[官方 Mesh Drawing Pipeline](https://dev.epicgames.com/documentation/en-us/unreal-engine/mesh-drawing-pipeline?application_version=4.27)。

当时确认的接口缺口：RGIMeshSubmission 收到 Mesh、Shader 及可变当前状态，
没有 Geometry/Material 的持久绘制来源；Shader Uniform 版本属于共享 Shader，
不能直接代表某个物体的材质/变换版本。FrameGraph 已有类型化资源读写声明，
但回调内部的资源修改仍即时发生，不能把有先后依赖的更新任意移到 Pass 前。

后续按一个完整复用闭环开发，不再以增加局部缓存数量作为验收：

| 部分 | 缓存/更新边界 | 必须保留的行为 |
|---|---|---|
| 绘制来源 | 渲染器代次、物体身份、材质/Technique、Pass、LOD/子网格及布局 | 多视图、阴影多 Pass、材质覆盖和嵌套绘制不能串用状态；无可靠来源走原准备路径 |
| 稳定绘制描述 | 管线、原生资源引用、绑定布局、顶点/索引流和 Draw 范围 | 绑定变化只使依赖它的记录失效；销毁/重建不能留下悬空原生句柄 |
| 变化数据 | 相机、物体变换、实例数据、动画和每帧参数 | 更新数据版本与 GPU 安全的存储范围，不把相机变化等同于纹理/顶点绑定重建 |
| 失效传播 | 材质/覆盖参数、资源存储、Sampler、Mesh 布局、Shader 变体及设备代次 | 首次准备登记依赖，修改时标脏；对不能可靠追踪的扩展保留保守回退 |
| 资源调度 | 利用 Pass 依赖安排上传、屏障与录制 | 保持 Draw/clear/copy/dispatch/readback 顺序；禁止未经依赖证明移动 GPU 写入 |
| 生命周期 | 缓存退出、场景卸载、原生资源替换、GPU 完成 | CPU 记录淘汰与 GPU 存储回收分开；预算包含实际被引用的原生页面 |

默认继续现有路径，新路径先以独立开关 A/B。首次准备、失效重建、稳定帧、
动态帧分别记录准备次数、上传字节、原生分配次数和资源回收情况；缓存命中率
不能替代整体 FPS。必须覆盖静态/移动相机、交替材质、纹理内容与 Sampler 修改、
VB/IB 替换、LOD、实例更新、Shader 重建、透明顺序、多视图、卸载与恢复。
仍要求 shader 和现有光照逻辑不变，并通过原有图像与帧率门槛。

已结束的参数内容哈希实验不能作为这项能力交付：静态3200 Draw 诊断命中率
约99.84%，但未提高吞吐；移动相机时大量未命中且明显回退。原始/实验16次
捕获一致；实验留在 build/rgi-parameter-state-cache，未并入运行时代码。
这证明“复用上传结果”仍可能被每 Draw 的内容查找成本抵消；下一步需要可靠的
来源/版本与失效契约，不能用全量参数哈希冒充低成本的稳定绘制记录。

## 2026-12-06 主线待办（临时问答不取消这些工作）

- 最新要求：阶段4继续推进，同时提前接入阶段6的可选Vulkan原生命令并行录制。**关闭RGIThread且关闭并行录制时，Vulkan FPS仍须独立达到或超过OpenGL，画面一致**；并行收益不能抵消串行路径的回退。
- 体积雾检查已找到并修复两个后端接入问题：功能检测只接受OpenGL43，以及Vulkan缺少空3D存储图像。未改体积雾算法或shader。完整Scene6的RGB差异从149040像素减少至6622；关闭雾后仍差6717像素，剩余差异尚未解决，不能宣布画面通过。新增空RGBA16F计算输出与GL对照通过。
- 参数缓冲改为256KiB页内对齐分配，整页所有GPU引用完成后才复用，空页缓存限制为64页／实际分配16MiB。77项Vulkan单测、155项材质对照和3840次并行绘制通过。3200 Draw串行／并行图片与GL相同，但短测仍明显慢于GL；继续剖析，未通过FPS门槛。
- 已接入可关闭的secondary command buffer录制：`jme.vulkan.recordingThreads`默认0，范围1..8；`jme.vulkan.recordingBatchDraws`默认64。沿用FrameGraph实际渲染Pass的边界与依赖顺序，在工作线程录制固定的原生状态；没有并发调用Java Pass回调，也没有改写上层shader。3840次透明绘制／裁剪／清屏的12帧压力检查，GL、串行VK、并行VK最终图逐字节一致；两个工作线程共完成120批。155项材质、4帧GPU Scene Forward、12帧动态实例与resize等回归通过。性能、完整场景与窗口仍未验收，具体证据见DEV_HANDOFF.md。

- GPU时间查询已接入并验证。修复Pipeline缓存的内容相等／身份哈希不一致问题；上传不再为释放staging等待队列，兼容2D/3D纹理内容更新复用存储，staging新增独立512份／16MiB原生内存缓存。74项Vulkan单测、467项状态对照及155项材质等对照通过。四次提交内纹理更新通过CPU像素oracle；原有543份shader/材质定义未改。
- 完整应用TestScene6首次短测尚未通过：640×360下GL/Vulkan吞吐约444/71FPS；上述修复后Vulkan依次约100/148/153/185FPS，五份Vulkan捕获逐字节相同。这些是顺序短诊断，不能作为稳定性能验收。GL/Vulkan仍有RGB及alpha差异；统一显式RGBA8/Depth24目标只隔离了alpha差异，RGB仍有149041像素不同、最大通道差78。原始数据保留在build/rgi-native-scene6-smoke。
- 缓冲更新已改为有序GPU传输，短小对齐数据录入命令，其余区间使用保活staging；六次连续部分更新（含未对齐及超过64KiB的数据）与GPU写入交错，通过两个后端的128KiB CPU oracle。继续完整应用、动态实例、窗口及性能验收，不将隔离测试通过当作整阶段完成。
- 独立应用上下文已接入：VulkanOffscreenContext无需OpenGL宿主，支持默认目标、帧边界resize及退出；67项Vulkan单测通过。测试发现并修复计算提交之间缺少SSBO发布屏障的问题：GPU Scene更新记录正确，但剔除计算读到新旧混合数据。修复后默认GPU Scene开启和关闭分别12帧逐字节一致，包含动态实例和三次resize。此上下文暂时明确拒绝RGIBypass=false及HDR显示请求；窗口／双线程／FPS仍待完成。
- 已冻结基线提交的432个示例main入口候选，见validation/rgi-existing-examples-86c712f.json；尚需逐个分类运行，清单不是验收结果。

- 最新资源进展：GPU完成后延迟释放已接入，postFrame不再仅为回收临时对象等待整队列；默认参数缓冲使用有预算的常驻映射缓存（512份／实际原生分配16MiB），CPU打包区复用。61项Vulkan单元测试、未提交命令删除依赖后的全图对照、155项材质和105项图元对照通过。仍有上传／读回同步，尚无FPS验收结果。

- 新增线图元验证：线段列表/条带、三角形线框、裁剪与状态恢复81项在共同线宽1下逐字节一致；Vulkan宽度1/2/3另通过水平线覆盖数量检查，不等于OpenGL宽线对照。可编程点大小及坐标另24项一致，共105项。
- 各向异性失败已定位到LOD选择：逐级纯色mip也不同；72/120压力用例仍失败。后续必须解决或明确说明不可消除的限制，不能改采样偏移硬凑单一场景，也不能省略失败项宣布完成。

- 阶段三：保留现有 RGIThread；进一步录制性能优化后置。窗口、输入、完整生命周期与性能验收仍未完成。
- 阶段四当前：普通材质、实例矩阵、分层/浮点/3D纹理及局部更新、多目标和共享渲染纹理、阴影比较采样、计算 SSBO/结构化 UBO、计算图像读写、间接绘制/计数和 GPU 顶点存储别名已通过隔离对照；仍不是完整后端验收。
- 新增隔离验收：三角形列表/条带/扇形的索引与非索引绘制、5项帧缓冲复制、9项单附件/MRT切换、3项主帧缓冲重定向均通过。实际 Scene6 暴露出环境捕获需要立方体面附件，正在补后端视图，不修改环境光照算法。
- 后续进展：2D mip／立方体面／数组层及浮点读回180项一致；S3TC/RGTC压缩纹理48项一致。旧GLSL声明已做后端适配。Scene6已能运行，但画面有差异，需合适相机、环境捕获及阴影的完整对照，仍未验收。
- Scene6 已使用完整物体范围取景；环境捕获面与球谐数据一致。已修复 Vulkan 适配器遗漏普通 Uniform 数组的问题，明显光照差异消除；Forward 剩余通道最大差1，Deferred/TiledGPU最大差2，严格画面验收仍未通过。52项 Vulkan 单测通过；不代表完整后端/FPS通过。
- MSAA 新增2/4/8倍存储、颜色解析、同采样数颜色/深度复制和逐样本读取：23项一致。原生深度解析已接入，但扩展测试中2/8倍的选样与本机OpenGL不同，完整MSAA精确验收未通过；4倍深度对照一致。53项Vulkan单测通过。
- MSAA4完整Forward/GPU Scene+Forward各4帧一致；Alpha-to-Coverage新增24项一致。各向异性过滤已接入全局默认/纹理覆盖及设备能力，但16:1 UV压力下72/120项mip采样仍不同；同样压力关闭各向异性则120项一致。严格差异仍待修复，不能算后端全部验收。
- 完整视口进展：Forward（含点光源、透明物体）及 GPU Scene + Forward 各4帧一致；Deferred 三路径能够执行，但增强场景第3帧仍有2个像素各差1个通道值，GBuffer 原始浮点数据一致，尚未通过精确验收。图形阶段 SSBO 写入→计算→CPU 读回和 shader 删除重建已通过。
- 阶段四剩余：图像的完整格式/视图矩阵、MSAA/分层目标和复制、其他图元与 shader 阶段、FrameGraph 全路径、资源回收与缓存、交换链/resize/SDR/HDR、两线程后端接入，以及完整案例画面/FPS验收。
- 自动 sRGB mipmap 的逐字节差异按用户要求后置，未修复；不能计作通过。
- 阶段五：PSO 收集、持久化清单、预算预热及冷/热启动验收仍待完成。
- 阶段六：在前述正确性与性能数据基础上，按实际瓶颈决定并行录制/异步计算，不以未实测的收益替代验收。

具体已跑测试和失败证据见 `../DEV_HANDOFF.md`，以下历史规划保留供核对。

**2026-12-05 最新顺序调整：**用户要求先恢复此前约1.84ms的双线程实现，将进一步优化后置，优先完成 VulkanDrv。
阶段三仍未验收完成，但不再阻止阶段四开发。当前门槛分别是：

- 当前 OpenGL 直接路径对比开发 RGIThread 前：画面一致，新版最多下降10FPS（用户随后明确放宽）；新版提升不限。
- Vulkan 直接路径对比 OpenGL 直接路径：画面一致、功能完整、FPS >= OpenGL。
- Vulkan 双线程对比 OpenGL 双线程：性能接近，沿用此前最多10FPS下降的限制。

独立 RGIThread 与 Vulkan 工作任务并行录制是不同开关。直接路径不应强制经过旧对象逐 Draw 快照兼容层。
后文关于阶段三必须先于阶段四完成的描述是此前顺序，以本次调整为准。


此前通用 FPS 门槛为：**新版 FPS ≥ 旧版 FPS − 10**；上方最新专项门槛优先。
提升幅度不限；必须固定工作量/画质/输出条件并交错复测，像素一致性要求不变。

2026-12-05 补充：用户接受简单场景下双线程模式额外约 **0.3 ms／帧** 的成本，
作为此类场景的补充验收目标；不能假定该成本在复杂场景中恒定。
复杂场景仍要实测吞吐量及 P95/P99；这项容差不自动放宽 Vulkan 后端或画面要求。

后置优化目标为同一 Scene6 配置下约1.9ms／帧降至约1.2ms／帧；尚未达到。
所有改动必须作用于通用引擎路径，禁止按场景名、资产或固定 Draw 数量设置特殊分支。

更新日期：2026-12-05。本文接续 [原始讨论](RGI_PARALLEL_PSO_THREAD_DISCUSSION.md)，当前按页首最新顺序推进；保留两线程路径，优先完成 Vulkan 后端，进一步双线程优化后置。原始讨论中的开发顺序保留为历史记录。

**当前已接入 LWJGL3 离屏应用两线程路径，Scene6 四条路径的连续读回一致；性能未通过，窗口、输入和完整生命周期仍待完成。** 离屏验证不能替代整个阶段 3 验收。新增队列用法见 [执行队列](RGI_COMMAND_EXECUTOR.md)，管线键约定见 [Pipeline Key](RGI_PIPELINE_KEY.md)。

本轮实现基于引擎 `86c712f656a2362e55901656c5512f08a433ddea`。该哈希是修改前基线，不是新功能提交号；后续提交及兼容 SDK 版本以根目录 `DEV_HANDOFF.md` 为准。没有构建、导出、安装或启动 SDK。

## 独立检查：关闭 RGIThread 与开发前 OpenGL 对照

按用户要求，以相同冻结程序和参数补跑 `repeat-02`，四路径16次图片仍全部一致。
Tiled GPU 本轮新版607.691／612.877FPS，历史版524.813／619.118FPS，
配对差值+82.878／−6.241，满足本轮10FPS门槛，上一轮317FPS低值未复现。
Tiled CPU 配对差值+23.660／+87.506；Forward 为−116.100／−181.193，
Deferred 为−24.286／−101.406，故整体性能仍未通过。没有丢弃此前失败轮次。
新增低频系统／测试进程 CPU 观察覆盖整个进程（含预热），不能据此精确归因测量区间。

2026-12-05：历史提交只导出至独立构建目录，工作区保留 RGIThread 实现。
历史版和当前版分别使用相同 JDK25／release11、测试程序、资产、相机和参数编译运行。
958 份当前编译输入在跑测后哈希不变，543 份 shader／材质定义未改动。
本次按用户最新指示允许新版最多下降10FPS，提升不限；画面仍须一致。

TestScene6，1600×900，GPU Scene 开启，关闭 VSync／限帧；每次预热12,000帧，测量6,000帧。
每条路径按历史／当前／当前／历史运行。下表 FPS 按两次总帧数除以总时间汇总，
不是中位帧时间的倒数。相邻配对保留独立结果，不以汇总掩盖异常轮次。

| 路径 | 历史版汇总 FPS | 当前版汇总 FPS | 两个相邻配对的新版减旧版 FPS | 图像 |
|---|---:|---:|---|---|
| Forward 离屏 | 636.690 | 611.850 | −6.406／−49.615 | 四次完全一致 |
| Deferred 离屏 | 528.188 | 528.710 | +6.183／−5.126 | 四次完全一致 |
| Tiled Deferred CPU 离屏 | 503.453 | 509.597 | −1.950／+13.480 | 四次完全一致 |
| Tiled Deferred Tiled Deferred GPU 离屏 | GPU 离屏 | 557.102 | 395.400 | +11.504／−293.456 | 四次完全一致 |
| Forward SDR 窗口 | 663.825 | 768.032 | +238.278／−74.111 | 四次完全一致 |

**整体性能尚未验收通过。** 同一版本的帧率也有明显波动：Forward 离屏历史版两轮相差118.853FPS，
Tiled GPU 当前版两轮相差205.574FPS，窗口历史版两轮相差252.908FPS。
这批数据不能单独证明稳定的代码回退，也不能确定某个后台进程或机器状态是原因。
离屏关闭 swap，窗口开启 swap；只在相同输出模式内比较图片，不能混用两种模式的 FPS。
保留原始失败和慢速样本，不据窗口有利的汇总值宣布通过；HDR、resize 等不在本次检查范围。

当前保留的双线程实现另行实跑四条路径，各48帧与参考完全一致，均观测到97个 GPU 完成帧并正常退出。
这项验证证明 RGIThread 运行链路仍在，不代表双线程性能或整个阶段三已验收。
证据位于 `build/rgi-execution-20261204/prethread-opengl-check` 及 `app-restored-baseline.log`。
完整 VulkanDrv 及其单线程 FPS >= OpenGL 的验收仍未完成，进一步双线程优化按用户要求后置。

## 目标线程职责

以下职责已接入 LWJGL3 固定尺寸离屏路径；完整窗口模式仍待实现和验收。

| 模式 | GameThread | RGIThread |
|---|---|---|
| `Bypass=true` | 游戏更新、场景更新、剔除、排序、FrameGraph Pass Java 回调和后端直接执行 | 不需要启用 |
| `Bypass=false` | 仍负责游戏和高层渲染工作，将稳定的绘制数据录入批次并发布 | 在所属图形上下文中按顺序消费批次、调用后端 |

这里没有另建一个负责全部场景渲染组织的常驻 RenderThread。FrameGraph Pass 的 Java 回调继续归 GameThread；仅凭图中两个 Pass 没有纹理依赖，不能让其 Java 回调并行。后续工作任务和 GPU 多队列是阶段 6 的独立优化。

当前两槽队列由 GPU 完成信号回收。发布后的命令可立即执行，不强制延迟到下一帧；
GameThread 可同时准备后续批次。槽位耗尽会背压，同步读回会等待前缀执行。
这项行为不等于已验收输入到呈现的端到端延迟。

帧率统计需要区分：`RESULT frame` 是相邻应用帧开始间隔的中位数倒数，
包含帧槽等待；`cpu_submit` 在双线程模式下只是应用准备耗时，`gpu_render`
只是 GPU 时间，两者倒数都不能代替整体 FPS。`THROUGHPUT` 用测量窗口内
帧数除以实际总时间。可选 `-DcompletionTiming=true` 在双线程测量边界读取
已有 GPU 完成信号累计的完整帧计数，输出 `GPU_COMPLETED`；不增加栅栏和逐帧等待。
同步读回前缀不计作完整帧。完成计数由设备泵观察，短窗口可能滞后；它也不等于呈现帧率。

2026-12-05 录制开销优化：CPU 绘制描述直接持有原生资源，单批对同一资源的
重复逻辑引用共用一次底层 CPU 引用，最后一次逻辑释放才解除保活；GPU 引用仍独立。
程序链接后发布只读的有效数值参数名称，生产线程按验证过的布局捕获参数。
冷程序仍完整捕获，生产线程始终保留完整纹理和采样器状态。链接后，单次绘制仅保活和
回放实际采样的纹理槽，以及与它们共享存储的采样包装，保留原始绑定顺序；
shader 默认纹理单元和显式导入的默认值继续生效。Bindless 录制仍未支持；
普通采样器诊断不能代替默认功能验收。
资源保活使用缓存的不可变依赖列表，每次使用仍检查退役状态；重叠依赖只计一次。
回放数值直接恢复到设备拥有的存储，数组的未覆盖尾部仍来自冻结的初始值。
这两项已通过核心和原生回放测试；最新交错 FPS 复测仍未达标。

不可变绑定描述共享已解析的资源依赖，使用时仍检查退休及上下文失效。
上一批参数缓存最多每程序 4096 个位置、每生产者 8192 个保留位置和 8 MiB；完整值比较后才复用，
绑定描述使用弱缓存，程序替换或关闭清理缓存。新增生命周期、采样顺序和默认值回归后，
恢复后1208 项核心测试通过，四条路径最近复跑各 48 帧逐像素一致；首次本轮 Forward
与一次直接路径出现小幅像素差异，尚未定位，保留失败记录，不能宣布稳定像素验收完成。
绘制包装共享不可变参数描述，只保存本次批次顺序；缓存描述的旧批次编号不会被复用。
每程序缓存最后一个等效管线描述，实际状态、拓扑或 patch 参数变化时创建新版本。
连续绘制在同一批内复用未变化的管线和顶点输入命令；视口、状态或输入变化会重发，
中间插入其他命令或开始新批次时重新发布完整状态。每次绘制的参数仍独立冻结。
纹理绑定缓存只比较本次绘制的有效依赖，并保留共享图像的采样顺序；检查本身不会
改变访问顺序映射。未变化的 image 读写视图复用描述，权限、采样或尺寸变化仍失效。
链接后的 image 单元也独立筛选，避免前序计算任务的无关绑定使绘制缓存失效。
不可变参数对应的单元掩码随绑定保存；只有参数快照身份仍一致时才能复用，
每次仍检查实际绑定身份与共享存储别名顺序，缺失单元后来绑定也会使缓存失效。
64 KiB 以内的小型只读 CPU 图像在内容修订变化时可逐字节比较复用；GPU 写入或
渲染目标／image 视图暴露过的存储不走该路径，源游标和脏标志保持不变。
稳定绑定复用已展开的生产线程依赖；缓存本身不持有引用，每次使用仍检查退役并获取保活。
准备线程直接复用不可变依赖数组，每个节点只在首次被持有时获取一次强源引用，最后释放时清除。
关闭后的票据不再持有计划数组，失败释放仍清除所有源引用；多票据、重叠依赖和旧句柄重注册
保持原有隔离。纹理跨槽复用同时检查完整源状态和当前存储身份，防止属性恢复旧值后复活
已被替换但仍在途的分配。普通目标命令直接持有已有布局或输出引用，每个描述符仍由具体
命令 scope 认证；读回请求继续使用独立注册的目标依赖。绑定同一目标不重复解析附件。
普通 CPU 顶点输入在共享关系未变时省略重复别名查询，数据修订与完整布局仍逐次检查；
共享输入始终解析当前存储，CPU 输入转为共享输入或共享关系删除后必须重新验证。
数值布局与类型检查合并遍历，未激活参数及布局变化后的剩余参数仍检查，
不可变快照的字节数只计算一次。资源保活查询在注册表锁内缓存当前 scope 的结果；
使用不引用 scope 的独立身份，避免长寿命资源保活整个旧批次。销毁、跨批引用和 GPU
完成规则保持不变，两个 scope 交错释放与重新持有已有回归覆盖。
输入快照的依赖数组、采样器匹配的有序槽位数组和 framebuffer 附件只读列表只创建一次；
重新绑定仍检查资源退役、实际槽位和共享存储别名顺序，不缓存失效检查的结果。
每个录制 scope 最多复用 1024 个空计数记录，记录不持有资源或源对象。
帧开始通过引用队列处理源对象回收通知，不再遍历全部驻留资源；失败的退休请求
单独保留重试。延迟通知必须匹配原登记记录，不能误删同句柄重新登记后的版本。
显式 `NativeObject.dispose()` 通过弱监听通知录制会话，即使源对象没有 GL ID 也能退休镜像。
其他线程仅排队，下一次生产线程 API 调用处理退休；封存命令与在途 GPU 使用仍持有旧版本。
重新捕获同一源会恢复监听，会话关闭撤销监听；普通原生对象管理仍按原有方式执行。
回放 setter 完整验证后保存不引用资源的执行批次标记，draw 检查标记仍属当前受保护批次；
提交、批次复用及失效后旧标记均拒绝，避免同一 draw 重复访问共享所有权表。
曾测试逐 Draw 无锁校验及发布票据数组，两项组合未显示性能收益，已按用户要求撤回。
整批释放时直接归还各个唯一资源的底层 CPU 引用，保留单条录制失败的逐项回滚。
普通数值参数只保留到全部 CPU 回放结束；OpenGL 上传调用已消费这些值，因此不把
Java 数值快照加入 GPU 栅栏引用数组。纹理、缓冲、程序及其原生依赖仍保活到 GPU 完成。
两个排队批次与未完成 GPU 的回归验证了两种寿命边界，未缩减 CPU 快照预算。
同一源缓冲因上传长度变化而被替换后，回放层仅在 CPU/GPU 持有全部结束后缓存其执行分配。
缓存上限为 32 项、1 MiB，计入原有回放总预算；需要空间时先逐出闲置项。
尺寸与访问提示一致时复用分配，新存储版本仍要求完整初始化，拒绝旧版本上传；
显式删除当前源版本不进入缓存，会话关闭释放缓存，上下文丢失只放弃旧原生名称。
已有级联长度变化、在途隔离、数据更新、条目/字节预算、失败重试和上下文丢失回归。
Scene6 本轮新路径为 480.764/501.438 FPS，旧路径 947.621/887.372；像素一致，
额外帧时间仍约 0.9 ms，未达到 0.3 ms；旧路径波动也较大，不能视为性能验收通过。

私有回放参数存储只在相同快照条目及数组尾部仍有效、且脏标志未失效时省略重复上传；
外部可变存储仍完整恢复，A→B→A 与数组尾部更新保持正确。
OpenGL 深度范围沿用状态缓存的失效契约；外部原生调用返回前仍必须 invalidate。
复杂场景 GPU 中位时间从约 0.229 ms 降到约 0.134 ms，接近旧路径约 0.138 ms；
总吞吐量仍受 CPU 限制，该局部收益不代表整体性能验收通过。
PrimitiveAllocator 保持由 JVM 回收的原语义，每个分配器仅首次显式销毁请求警告，
避免执行线程逐资源写日志阻塞；它不因此获得确定性的原生内存释放能力。

## 用户确认的开发阶段

| 阶段 | 工作范围 | 完成门槛 | 当前状态 |
|---|---|---|---|
| 0．固定基线 | 固定场景、相机、分辨率、画质、输出模式和四条渲染路径；增加大量独立 Draw 的 CPU 提交场景 | 保存参考像素、帧时间及硬件/驱动/JDK 信息；分开记录 CPU 准备/提交、GPU 渲染和呈现 | 两场景四路径及 3200 Draw 的 ABBA 像素一致；早期 Draw 夹具只覆盖默认提交迁移；实际双线程 3200 Draw 仍明显落后，未通过 |
| 1．稳定数据和资源契约 | 冻结每次 Draw 的矩阵、材质参数、资源绑定；定义上传、替换、销毁、在途使用和 Pipeline Key | 同一 shader 的不同绘制保持各自参数；录制后卸载不会破坏在途资源；完整普通 Material 链覆盖 | 公开显式参数快照和 OpenGL retention 子集已实现；不能标记整个阶段完成 |
| 2．命令列表及同线程回放 | 绘制、计算、资源绑定、上传、屏障；明确读回、原生互操作、异常和同步点；复用批次存储 | 同一输入直接执行与回放画面、顺序一致；失败和取消无泄漏；完整命令覆盖 | 显式 Draw/Dispatch、上传、Pass、屏障及有界队列已实现；完整 legacy 资源/同步操作仍待接入 |
| 3．真正两线程 OpenGL | `Bypass=false` 发布批次、RGIThread 拥有 GL 上下文；有界队列、在途帧预算、背压、读回、resize、关闭和异常恢复 | 实际普通场景在两线程执行，时间线证明工作重叠；两种模式画面一致，性能、延迟和资源回收通过 | 离屏应用接入、两槽和画面对照已通过；性能失败，窗口等生命周期待完成 |
| 4．完整 VulkanDrv | 完整旧材质与渲染路径、资源绑定、计算/间接绘制、GPU 完成信号、延迟销毁、交换链、resize、SDR/HDR；SDK 嵌入另验收 | 按登记的现有案例矩阵逐项运行，画面与旧 OpenGL 一致，帧率达到下述门槛；不能只封装已有最小后端 | 仍是显式离屏子集；完整后端未实现 |
| 5．PSO 收集与预热 | 复用阶段 1 的 Key；资产预测、运行收集、项目清单、预算预热、设备缓存及失效重建 | 冷启动/预热后的固定路线对照；记录首次创建阻塞、缺失 PSO、加载时间和 P99；必需管线绘制时已就绪 | 未实现完整系统 |
| 6．按实测进一步并行 | CPU 录制瓶颈时评估大型 Pass 分批和任务并行；GPU 瓶颈时另评估异步计算、多队列 | 每项单独同画质 A/B；有可复现收益且没有顺序、同步、内存或尾延迟退化 | 后续可选优化 |

阶段 3 必须在阶段 4 之前形成可用的两线程 OpenGL 路径。阶段 4 的目标是整个 Vulkan 后端，并非将目前显式资源示例跑通就算完成。

## 每阶段共用的验收门槛

1. **画面完全一致。** 固定输入下，旧路径与新路径的最终读回像素必须一致；保留原始 RGBA、哈希和差异结果。不能用“肉眼差不多”、修改参考图或放宽像素阈值代替通过。跨 API 有差异时先查深度、坐标、资源布局、采样和格式契约，继续修复。
2. **帧率保持或提高。** 用户在 2026-12-04 明确将可接受差值调整为绝对 **10 FPS**，替代先前的 1～5 FPS 门槛。工具使用 10 FPS 作为最大退化和重复测量散布门槛，提速不限。它不是 10% 容差，也不是免测理由。逐场景、逐路径验收，不能用平均收益掩盖单项退化；差几十帧的结果仍不接受。画面逐像素完全一致的要求没有放宽。
3. **控制测量条件。** 同一 GPU、驱动、JDK、窗口尺寸、VSync/限帧、SDR/HDR、资源和质量设置；充分预热，按旧/新/新/旧（ABBA）运行。性能采样期间不并行编译或运行其他 GPU 诊断。若旧版自身波动已超过门槛，记录为“尚未验证”，继续排查，不能宣称新路径通过。
4. **遵守 Windows P0 呈现基线。** 参考 [渲染路线图](../RENDERING_QUALITY_ROADMAP.md) 的 P0。帧循环、CPU 准备/提交、GPU 渲染、共享资源同步、最终呈现和限帧必须区分。工具的 `platform_gap` 不是独立测得的纯呈现成本；目前已有的中位数/P95 也不等于完整的阶段 3 时间线或 P99 验收。
5. **默认保留 shader。** 本轮不修改 shader。后续优先通过后端适配保留上层源代码；确实必须调整声明时，也须单独记录原因并重新进行完全一致的像素验收。PBRLighting、Lightmap、Light Probe Volume、EnvironmentLight 按现有功能做回归，不能借本项目改写其光照逻辑。
6. **编译不等于交付。** 还需覆盖重复开关场景、在途卸载、取消、异常恢复、窗口缩放、关闭、资源回收及输入延迟。某个平台、案例或输出模式未测，就明确保留该验收项。

## 已实现 API

### 参数快照

`RGIShaderBindings.Value`、`Descriptor` 与 `RGIValues()` 复制支持的数值参数，包括向量、颜色、四元数、矩阵和数组。`FloatBuffer`/`IntBuffer` 按当前位置到 limit 读取，不移动源 position/limit；打包矩阵使用列优先排列。原始值后来改变，不会改变已创建的 descriptor/绑定。

纹理、UBO、SSBO、Image 等资源参数保存 RGI 资源句柄身份，不复制其 GPU 内容，也不等于后端已经支持所有这些参数类型。直接传入 legacy `Texture`/`BufferObject` 包装器会明确拒绝；descriptor 也不能在其来源对象被其他线程同时修改时安全复制。

```java
// 第一步：准备本次参数。普通应用依旧使用 Material/J3MD。
ColorRGBA tint = new ColorRGBA(1, 0, 0, 1);
RGIShaderBindings.Descriptor red = new RGIShaderBindings.Descriptor(program,
        new RGIShaderBindings.Value("u_Tint", VarType.Vector4, tint));

// 第二步：修改原变量不会改变 red 的颜色。
tint.set(0, 1, 0, 1);

// 第三步：在设备所属线程创建并复用绑定。
RGIShaderBindings redBindings = device.RGICreateShaderBindings(red);
// 要改变参数时创建新的 Descriptor/绑定；重新使用 redBindings 可恢复红色。
```

复制发生在显式参数创建边界，未给现有 legacy 每个 Draw 强行增加快照或命令对象。普通 Material 的可变 `Shader`、dirty flags、纹理/缓冲包装器仍需后续完整适配。

### CPU 命令列表

`RGICommandList` 实现 `RGICommandContext`，支持 Pipeline、ShaderBindings、VertexInput、直接/索引/间接绘制和 Dispatch。标量按值保存，间接绘制统计数组复制到可复用存储。默认初始 64 个槽位、最多 65,536 条命令；可以通过构造器设置。每条普通命令不创建独立对象。可变长度数组的字节数不受命令条数上限约束，需要调用方另设批次内存预算。

一个列表只有一个录制者。`begin()` → 录制 → `seal()` 后，通过队列、`join` 等所有权交接给设备线程；封存批次只能 `execute()` 一次。成功后可重新 `begin()`。尚未执行的批次可 `discard()`；正在录制时仅生产者能取消，正在执行时不能取消。

回放异常会释放 CPU 持有并标记 `FAILED`。已经部分执行的批次不能重试；先恢复后端状态，再开始新批次。列表现在也记录完整资源 Pass、transition、绑定、buffer upload、submit/wait 和中立屏障。上传只复制源 buffer 的剩余字节，不改 position/limit/mark；默认每批最多 16 MiB，可单独配置。资源创建、读回、销毁、窗口呈现和 legacy 原生互操作仍由设备线程显式完成。录下 Wait 只在消费到该命令时阻塞设备线程，不会让录制线程自动等 GPU。

### OpenGL 资源生命周期

通过正式 `RGIInterface` 入口创建公开资源，在所属设备线程取得 `RGIGetResourceRetention()`，然后安全发布给录制线程。provider 支持传递持有：例如 bindings 同时持有 program 和纹理/缓冲依赖，vertex input 同时持有顶点/索引缓冲。当前不接受 legacy 导入句柄。

```java
// 第一步：设备所属线程已创建 program、pipeline、bindings、input 和 target。
RGIResourceRetention retention = device.RGIGetResourceRetention();
RGICommandList batch = new RGICommandList(retention);

// 第二步：在生产者线程录制。此方法本身不接触图形上下文。
batch.begin();
try {
    batch.RGISetGraphicsPipeline(pipeline);
    batch.RGISetShaderBindings(bindings);
    batch.RGISetVertexInput(input);
    batch.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
    batch.seal();
} catch (RuntimeException | Error failure) {
    batch.discard();
    throw failure;
}

// 第三步：通过有同步保证的交接，将 batch 交回设备所属线程。
// 当前可运行示例使用 producer.join()；这里不是新增的应用 RGIThread。
device.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
device.RGIBeginResourcePass(target, 0, 0, 0, 1);
try {
    batch.execute(device.RGIGetCommandContext());
} finally {
    device.RGIEndResourcePass();
}

// 第四步：CPU 回放已释放录制持有。需要读回时单独执行其同步流程。
device.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
device.RGIReadRenderTargetResource(target, pixels);
// 取消尚未执行的批次用 batch.discard()；不再使用的资源在所属线程销毁。
```

`execute()` 只代表 CPU 消费完成，不代表 GPU 完成。资源释放规则如下：

- 资源被录制持有后，所属线程仍可请求 `RGIDestroyResource()`；新 retain 会拒绝，已有批次仍可完成。最后一个 CPU 持有释放后入回收队列。
- release 可以来自生产者取消或消费者回放，不执行跨线程 native 删除。GL 所属线程在 pass 外的 EndPass、Submit、Wait、PostFrame、Close 安全点回收。
- 原生删除沿用 GL 对已提交使用的生命周期语义；已有低层资源销毁路径仍包含等待。当前没有完成通用 GPU fence 帧槽、上传池或异步延迟销毁系统，不能宣称它们已经零等待。
- 有未完成录制持有时，Close/Cleanup/上下文重置在改变资源状态之前拒绝。应先执行或取消批次，再关闭或重置。重置后要重建句柄。
- 普通入口在资源被持有期间禁止原地改写，包括通过 vertex input 间接持有的缓冲。`RGIRecordedResourceRetention` 给每个列表独立 scope；仅在该 scope 独占所有引用时，才授权回放它录下的有序上传。其他批次/全局持有仍会拒绝写入。检查与上传使用同一同步区间，避免检查后发生 retain 竞争。此约束不替代未来的资源版本池。
- 注册失败回滚分配；回收等待失败保留队列，之后可由所属线程的 PostFrame/Close 重试。程序不能忽略后端执行异常后继续假设所有状态有效。

其他后端默认不提供 retention，调用该方法会抛 `UnsupportedOperationException`。`RGIResourceRetention.callerOwned()` 是明确由调用者管理资源的低层策略：必须自行保证所有依赖直到 CPU 和 GPU 完成前不修改、不销毁、不复用。它不会自动获得 deferred destruction，不能作为缺失后端支持的静默替代。

`TestRGIResources` 的 Vulkan 回放用的是 `callerOwned()`，因为该同步夹具一直持有资源到读回完成；此结果不证明 Vulkan 已具备录制后提前销毁能力。

## 当前验证结果

2026-12-04，首轮定向 Java 检查共 **81 项通过，0 失败/错误/跳过**：

| 测试类 | 数量 |
|---|---:|
| `RGICommandListTest` | 10 |
| `RGIShaderBindingsSnapshotTest` | 13 |
| `OpenGLResourceRetentionTest` | 6 |
| `RGIExplicitResourceValidationTest` | 31 |
| `RGIExplicitMainPathTest` | 17 |
| `RGIArchitectureTest` | 4 |

引擎、examples、Vulkan 编译通过。中途 JVM/测试 worker 曾以 `0xC0000005` 退出，保留失败日志；最终上述测试重新执行通过，不把进程崩溃记作断言通过。此次定向 Java 检查排除了 `:jme3-core:compileTestGroovy`，没有声称运行完整 core/Groovy 测试集。

原生 `TestRGIResources` 在 OpenGL 和 Vulkan 分别通过 128×96、160×112 两个尺寸的 direct/replay 逐字节比较，两个后端同尺寸 SHA-256 也一致：

| 尺寸 | 两后端共同 RGBA SHA-256 |
|---|---|
| 128×96 | `ddd671222c313aa23a149f518bcee85ca863f8e68995abe71b6169e231bdb9ba` |
| 160×112 | `2d5535c8be1d1b6a8fd103d019f935eee9f5b8e4eec2f948c46ae570702933d3` |

OpenGL 还通过录制后请求销毁 bindings/texture 的回放与回收验证，以及回到原 Material 路径后的画面恢复。日志记录的 GPU 为 NVIDIA GeForce RTX 5080，OpenGL 4.3，驱动 621.01。这里只证明该显式离屏用例，不证明完整普通场景或所有案例已经跨 Vulkan 跑通。

最新联合检查中 core 针对性测试扩大到 514 项（含执行队列 24 项），另有窗口计时 7 项，均通过；examples/Vulkan 编译通过。LWJGL 普通测试编译被已有 `ProbeParallaxShaderTest` 的未检查泛型警告阻止，因此用临时 init script 仅编译新增窗口计时测试，没有修改 Probe 代码；这不是全量测试结论。最新证据为 `gradle-ubo-reset.log`；首次运行的 LWJGL 测试 JVM 在启动时发生 0xC0000005，失败日志保留。三个新增屏障测试曾因 Mockito 外部 agent 启动失败而未执行断言，改用普通 Java 记录器保留原断言后重跑通过。

后续原生测试增加“录制后破坏源上传字节”和两槽队列连续 32 批，两后端、两尺寸的读回仍与上表一致。队列验证了真实生产/消费线程和回收/背压，尚未覆盖普通应用窗口的 `Bypass` 切换。旧材质数值快照的首次原生检查在无纹理材质的整数参数处失败，接入链接后反射后通过：修改源参数、删除源程序、重新编译、再回放旧快照及恢复普通 Material 的输出均逐字节一致。有效数值数组必须完整覆盖活跃跨度，未知 GPU 尾部和尚未支持的资源参数明确拒绝。

普通 Material 录制适配器后来增加了数组历史与初始状态契约：冷启动以链接初始值为基底，producer 累积每次前缀更新，每个 Draw 冻结独立版本。中途接管已有 native shader 时，必须在设备线程显式捕获完整 uniform seed；不能把未知历史尾部补零。失败、丢弃或取消的批次使依赖它的后继失效，恢复时建立新的 producer/seed。现有 Lighting 的短数组上传已在真实 GL 上通过直接绘制、回放、恢复旧路径的逐字节对照；数字参数和纹理 A/B/A 也仍通过。证据 `native-history-recording-debug-retry.log`。当前历史与资源缓存是有限的累计预算，尚未完成流送时的版本回收，也未完成普通应用两线程路径或新 FPS 验收。

显式 `BufferBinding` 支持 UBO/SSBO 的固定块名、binding point 和字节范围，创建时检查所有活跃块、设备对齐和容量，依赖进入 retention。`TestRGIBufferBindings --verify` 在实际非零 offset（UBO 256、SSBO 16）验证 A/B/A、录制回放、录制后销毁、非法范围和普通 Material 恢复；三个资源输出哈希均为 `e48c6897ccc8267363d951cdc0c0167155407299f576783f4e0b477440f6f814`。本例、数值镜像和原显式例子都开启 `-Drgi.debug=true` 通过。Vulkan 对新 block/range 能力明确拒绝，旧资源例子的输出保持一致；不能据此称其支持 UBO/SSBO。

独立 `RGISampler` 与 `SampledTextureBinding` 现已通过实际 GL 验证，当前范围是单 mip 的二维纹理，不能据此声称支持完整旧材质纹理类型。`TestRGISamplers` 检查过滤/寻址、同一次 Draw 的同纹理双采样器、A/B/A 直接绘制与录制/延迟销毁回放，A/B/A 哈希一致为 `7ea1d922c1aa366690e40137429f318d436b7ffc58cc905e730e735586064891`。资源关闭前后原 Material 的像素均保持 `5c305448997d159a132f45bf092b22b192cecbc7c9dfcebbf5e02d13d455a2f1`。采样器绑定清理失败会阻止后续 Draw/Dispatch，直到重试清理成功，防止污染原有路径。

GPU 完成 token 的独立契约见 [GPU completion](RGI_GPU_COMPLETION.md)。实际 GL 两个尺寸验证提交、只读跨线程状态、错误线程拒绝、有限等待和终态退休，再读回相同像素。Vulkan 当前明确拒绝该可选接口。CPU 批次到 GPU 资源持有的移交已通过 `tryExecuteTrackedResources` 接入显式资源，包含执行前预留预算、完成后退休及失败隔离，见 [GPU 资源移交](RGI_GPU_RESOURCE_HANDOFF.md)。现有直接路径仍可能未追踪使用，不能移除它的销毁同步；普通应用帧槽尚未接入。

新增可选 `LwjglFrameTiming` 诊断，默认关闭，分别记录回调、最终 resolve/blit、swap、postFrame、限帧和事件处理；HDR 的 lock/unlock/present 是 resolve/blit 内嵌区间，不能重复相加。`TestWindowFrameTiming --verify --frames=120` 在 SDR 和实际 FP16 scRGB HDR 下通过，关闭采样后序列停止增长。这里测的是含等待的墙钟耗时，不是 GPU 或线程 CPU 时间；限帧诊断不作为 FPS 验收。基准脚本的 `-WindowTiming` 需宿主有该 API，旧基线缺失时明确失败，不能与旧无诊断样本直接混用。

TestScene6 Forward 的 current-only P0 诊断（2560×1440 全屏，预热/采样各 5000 帧）通过全部窗口样本归属检查，RGBA 与旧基线一致。中位数：帧 1.4734 ms、GPU 1.327424 ms、application 1.0643 ms、swap 0.4048 ms、最终 blit 0.0048 ms、postFrame 0.0101 ms。本轮平台 gap 主要在 swap 墙钟耗时；不能据此认定先前全部 ABBA 波动有同一个根因，且不能把这些含等待的 CPU/GPU 数字直接相加。该诊断不是新旧帧率验收。

`tools/rgi/GenerateRgiDrawScene.java` 生成固定的 3200 Geometry 压力场景，所有对象共用 mesh/material。对照脚本传 `-DisableGpuScene`，两版本一致禁用自动 GPU 合批；特殊场景元数据固定正交相机，并校验实际提交计数。短烟测确认 3200 次提交且截图覆盖全部网格，不能把 40 帧预热、60 帧采样的结果当作性能门槛通过。生成资产仅写验证目录，已有文件拒绝覆盖。

该夹具随后完成完整 ABBA：2560×1440 全屏，预热 5000、采样 10000，RunId `eb1083f1af7b467390b23fac1086826b`。四次像素完全一致，每次实际提交 3200，GPU 查询覆盖率 100%。旧路径两次 299.106/307.163 FPS，新路径 293.763/298.169 FPS，配对 303.08/295.95，差 -7.13 FPS；旧路径散布 8.06 FPS。最初按 5 FPS 判定未通过；用户随后明确接受 10 FPS，**同一份未修改的测量数据按新门槛复核通过**，报告另存 `checked-summary-tolerance10`，保留原报告。这仅验证该测量提交的默认路径，不能代表后来新增功能或尚未实现的双线程路径。GPU 中位约 0.072 ms、CPU 回调约 3.2～3.35 ms。JFR 等诊断结果与验收数据分开保存。

### 普通材质录制的最新覆盖

普通 Material/RenderManager 已接入内部录制适配器的数值、顶点和 CPU-owned 二维纹理切片。
纹理按内容版本复制，采样状态独立冻结；弱 identity 缓存避免 Image 的内容哈希和可变 hashCode。
同一图像的多个包装器按原绑定顺序回放，保留原路径的共享采样状态行为。

统一构建的原生 GL debug 验证 ColorMap A/B/A、源修改/删除、共享图像双包装器及关闭回放器后
恢复普通 Material，全部逐像素一致。旧纹理 SHA256 为
`7476bebe0f90fc53451b72680036638d04e6afddac7ede66f2c66d49ad2f5bc6`，
修改后为 `ac798bc26e637a8c0f937ff56ec6bb47a1795566ad2d6d7bbbeb6474ceaa1b96`。
这仍使用固定调用方目标，尚未覆盖完整 FrameGraph、GPU-written 图像或应用 RGIThread。
本次未重新测量 FPS，不能沿用此前默认路径的 10 FPS 结果给它验收。

### 用户关闭其他 3D 软件后的实际场景复测

之前用户仍在运行 SDK/其他 3D 软件期间取得的 FPS 不用于验收。用户指定以
TestScene6 替换缺少 GI 资源的 TestScene2。测试期间没有构建或启动 SDK，
没有并行编译。资产只读，运行前后两个 J3O 的哈希保持一致。

2026-12-04，RTX 5080 / NVIDIA 621.01 / Temurin JDK 25，2560×1440 全屏，
VSync 和引擎限帧关闭；每次预热 2000 帧、采集 5000 帧，按旧/新/新/旧运行。
`parity-clean/measurement.json` 的 RunId 为 `0d6efc6a40a944619fe89a3898471cdd`，
状态 Completed。32 次运行的八组 RGBA 对照均逐字节一致，GPU 查询覆盖率均为
100%，日志没有资源缺失异常。已经检查两个场景的截图，图像不是纯色占位。

下表 FPS 是两次 frame median 平均后的倒数；**所有行均因同版本重复测量
散布超过当时的 5 FPS 而未通过稳定性验收；按最新 10 FPS 重判仍全部未通过**，不能将部分正差值认定为已证实提速。

| 场景 | 路径 | 旧版 FPS | 当前 FPS | 差值 | 像素 |
|---|---|---:|---:|---:|---|
| TestScene6 | Forward | 585.91 | 570.83 | -15.08 | 完全一致 |
| TestScene6 | Deferred | 527.86 | 503.94 | -23.91 | 完全一致 |
| TestScene6 | TiledDeferredCPU | 521.63 | 554.60 | +32.97 | 完全一致 |
| TestScene6 | TiledDeferredGPU | 539.90 | 570.65 | +30.75 | 完全一致 |
| TestScene8 | Forward | 2556.89 | 2575.99 | +19.10 | 完全一致 |
| TestScene8 | Deferred | 1718.21 | 1600.90 | -117.32 | 完全一致 |
| TestScene8 | TiledDeferredCPU | 1338.33 | 1424.30 | +85.97 | 完全一致 |
| TestScene8 | TiledDeferredGPU | 1728.91 | 1676.59 | -52.32 | 完全一致 |

追加 TestScene6 Forward 长预热：每次预热 15000 帧、采集 15000 帧，其余设置相同。
`parity-long-forward/measurement.json` 的 RunId 为 `63637e04c46644f5be916f3e8bb1fab3`，
状态 Completed。四次像素仍完全一致，GPU 查询覆盖率 100%。

| 顺序 | FPS | CPU 回调中位 ms | 回调外中位 ms | GPU 中位 ms |
|---|---:|---:|---:|---:|
| 旧 a1 | 646.12 | 1.4488 | 0.0739 | 1.327296 |
| 新 b1 | 663.53 | 1.3481 | 0.0933 | 1.329312 |
| 新 b2 | 662.73 | 1.4156 | 0.0698 | 1.346912 |
| 旧 a2 | 670.96 | 1.0899 | 0.4217 | 1.349760 |

长预热配对结果旧 658.31、新 663.13（+4.82 FPS），但旧版自身散布仍为
24.84 FPS，新版为 0.79 FPS，因此严格验收仍为 UNSTABLE，不宣称通过。

源码复核确认普通 legacy Draw 未新增参数深复制或 retention 锁；新增每帧回收入口
在没有公开显式资源时仅作空检查。这不能证明零成本，也不能替代 FPS 验收。
当前回调内/回调外的耗时分布变化，不能定位到某个 native 等待：现有公共接口
没有独立暴露 SDL swap、最终 blit、HDR lock/unlock/present 的分段时间。
`AppProfiler` 可细分逻辑与场景准备，`ThreadMXBean` 可辅助区分线程 CPU 消耗与
墙钟时间，但其差值也不能直接命名为 GPU 等待。后续 P0 诊断应先补齐这些证据，
不通过降低画质、改 shader、限制帧率或反复重测直到偶然通过来满足门槛。
耗时在回调内外的位置发生变化；当前数据不足以把波动归因于特定驱动、
JIT、呈现路径或此次修改，下一步要进一步按 P0 区分真实 CPU 工作与等待。
保留失败数据，不能反复重跑直到偶然出现 PASS 后丢弃失败组。

本轮验收的是当前默认 OpenGL 直接路径的回归读回；尚未加入应用级 Bypass
模式，因此没有双线程路径的实测 FPS。HDR/最终显示转换、SDK 内嵌视口及
完整 Vulkan 场景也未包含在这些实际场景测量中。

本地原始证据位于 ignored 目录 `build/rgi-execution-20261204/`：`compile-tests-final.log`、`native-gl-final.log`、`native-vulkan-final.log`，测试 XML 位于 `jme3-core/build/test-results/test/`。这些运行文件用于本机复核，不替代仓库中可重跑的测试源码。

## 重跑入口

以下只编译引擎并运行独立诊断，不构建或启动 SDK。使用项目要求的 JDK 和依赖配置。

```powershell
.\gradlew.bat :jme3-core:test `
    --tests 'com.jme3.renderer.rgi.*' `
    --tests 'com.jme3.renderer.opengl.OpenGLResourceRetentionTest' `
    --tests 'com.jme3.renderer.opengl.RGIExplicitResourceValidationTest' `
    --tests 'com.jme3.renderer.opengl.RGIExplicitMainPathTest' `
    --tests 'com.jme3.renderer.opengl.RGIArchitectureTest' `
    :jme3-examples:compileJava :jme3-vulkan:compileJava

.\gradlew.bat :jme3-examples:rgiOpenGLResourceSmoke
.\gradlew.bat :jme3-examples:rgiVulkanResourceSmoke
```

OpenGL smoke 需要 OpenGL 4.3；Vulkan smoke 需要可用的 Vulkan 图形设备、可选 `jme3-vulkan` 和 shaderc。两者入口均为 `jme3test.renderer.TestRGIResources`，无交互按键。Vulkan 只有独立离屏图像，没有窗口交换链。

实际场景基线工具为 `tools/verify-rgi-parity.ps1`。显式指定不可变基线 revision、资产路径、依赖 classpath、native 目录、场景和输出模式；默认运行四条路径及 ABBA 次序。完成采样后，使用下面的只读汇总入口检查逐项像素和帧率：

```powershell
.\tools\rgi\summarize-rgi-parity.ps1 `
    -ResultsPath build/rgi-execution-20261204/parity-clean `
    -Scenes TestScene6,TestScene8 `
    -MaximumFpsDifference 10 -AllowFpsIncrease
```

场景列表应与实际采样保持一致；缺日志、缺图或缺路径会失败，不应缩减检查列表来隐藏遗漏。旧 direct 路径当前继续作为默认运行方式；移除低层诊断时结束资源 pass，并重新绑定后续渲染需要的 framebuffer、viewport、clip 和资源状态，不能假设低层命令自动恢复全部 legacy 状态。

## 接下来的开发边界

先补齐普通 Material/Geometry 的稳定绘制数据与 legacy 资源入口：共享 Shader dirty flags、Uniform、Texture/Image、VertexBuffer、上传和删除都不能只保留 Java 引用就跨线程。还需完整识别同步读回、native 插件以及窗口/HDR 互操作的执行归属。

随后扩展命令覆盖与有界交接，再接入窗口上下文和应用两线程循环。SDL 事件、swap、HDR blit、AWT/Canvas 锁和上下文销毁需要分别确定归属并验收。通过阶段 3 后再进入完整 Vulkan 与 PSO 阶段。此清单属于未完成工作，不是当前功能说明。

CPU-owned 立方体、3D、二维数组纹理与普通 UBO 后续也已接入录制。UBO 使用独立执行缓冲，逐 Draw 校验活跃块覆盖、缓冲大小及绑定槽，沿用旧驱动的 8 槽限制；GPU 写入的 SSBO 尚未接入。原有 TestUBO 材质结构校验产生绿色，修改结构后的负例产生红色，两版本回放及恢复旧路径均逐字节一致（`native-ubo-reset-debug.log`）。首次原生检查定位并修复了 BufferObject 删除 native 对象后没有重新标记上传的问题；修复不改变 CPU 内容版本。现有 shader 未修改。累计缓存仍需整合可回收版本与 GPU 完成持有，不能用于无限动态更新，也不表示阶段 3 已完成。


### 普通材质多 Pass 录制检查点（2026-12-04）

已接入显式输出 epoch、帧缓冲绑定、独立清屏、带 scissor 的颜色/深度矩形复制，以及附件写入后的纹理采样。CPU 测试覆盖 MRT、mip/face/layer 初始化状态、失效输出拒绝和复制异常后的状态恢复。未知 GPU 内容不会被当成已知 CPU 上传内容；输出尺寸改变前必须清空旧 epoch 的在途工作。此切片暂不支持多重采样纹理存储。

`gradle-frame-recording.log`：640 项核心定向 Java 测试和 7 项 LWJGL 计时测试通过，examples/Vulkan 编译通过。测试选择和已有 Probe 测试编译限制沿用上文，未声称全套测试通过。

`native-frame-recording-debug.log`：完整数值、纹理、UBO 夹具通过；新增两 Pass 渲染、scissor 颜色/深度复制、删除源 FBO/Image 后回放和恢复旧路径均逐字节一致（SHA `fa0753696d1bfd5f2a3b85e210cb18ac34d77140e3f3d3d8965c00b3d68c9bbf`）。MRT 清屏后采样第二附件也一致（SHA `2a4d498fd08a33b61a1b6fadac3d22c1942718d50885b1cd10033ac4a5a064d8`）。543 份 shader/material 哈希未改变。

这些是阶段 2 的正确性结果，不是应用级 `Bypass=false` 或帧率验收。普通录制资源仍待接入 GPU 完成持有和可回收预算；SSBO、image、bindless、sampler array 以及完整 FrameGraph 覆盖仍未完成。


### 录制资源持有与真实场景接入（2026-12-04）

普通录制 session 已接到 driver 共享的 CPU/GPU retention；临时命令、数值状态、纹理、缓冲和 framebuffer 依赖在 GPU 完成退休后释放。父对象实际析构成功后才解除对子资源的拥有关系。固定 Renderer 的录制 scope 保持 RenderManager/processor 原有引用，GLRenderer 通用方法也遵循路由；不支持的原生专用调用明确拒绝。

`gradle-recording-lifecycle-retry.log`：681 项核心定向测试 + 7 项计时测试通过，examples/Vulkan 编译通过。首次测试 JVM 以 0xC0000005 退出，失败日志保留。`native-recording-lifecycle-debug.log`：迁移到 tracked session 的完整数值、纹理、UBO、两 Pass/MRT 夹具通过，原有 RGBA 哈希不变。

新增 `com.jme3.renderer.opengl.TestRGISceneRecording` 用完整应用帧做同线程诊断。TestScene6 的纯 Forward direct 跑完四帧；record 首次失败定位到 `GiPagePool.upload` 使用的局部纹理上传，尚未产生可对照图。正在补后端命令，不改 GI 或 shader。该诊断明确关闭 GPU Scene；原四路径基线的 Forward 默认开启 GPU Scene，仍需 compute/SSBO/间接绘制能力，不能混为同一验收案例。流送内容也须在可对照状态下比图，刚启动的不同驻留进度不代表画质差异。无新 FPS 验收，也未完成阶段 3。


### 局部上传与同步边界进展（2026-12-04）

`gradle-recording-uploads.log` 的 712 项核心定向测试和 7 项窗口计时测试通过，examples/Vulkan 编译通过。RGB8 奇数行宽和 RGBA32F 上传在源修改/删除后仍逐字节一致（`native-patch-corrected.log`）；FBO 与 sampler 使用同一执行分配。首次失败来自测试序列两侧未恢复相同 viewport，失败日志保留。真实 Scene6 录制已越过 GI 局部上传，下一缺口是环境光烘焙的同步读回，尚未宣称整帧一致。

同步边界的命令录制测试和固定 facade 的同一 scope 暂挂/恢复测试通过；原生六面读回及真实场景接入仍在开发。读回必须先执行前面的命令并成功发布结果，不能让生产线程直接调用图形驱动。

阶段 3 的宿主设计仍待实现：保留窗口线程作为 RGIThread 和 SDL/WGL 所有者，新增 GameThread 执行应用/FrameGraph；应用 facade 长期归 recorder，设备持有独立引用。当前最终 blit 仍访问应用 RenderManager/Camera，须在准备线程录成稳定命令。SDL 事件复制和输入请求桥、不可变输出 epoch、GPU 完成后帧槽回收，以及关闭/resize/重启的排空协议均是必需工作。现有同线程 scope 暂挂不能代替跨线程提交。


同步读回已通过 `gradle-recording-readback.log`（737 项核心 + 7 项计时；examples/Vulkan 编译）和 `native-readback.log`（退出码 0）。六个 cube face、同步结果及同一 pending draw 续录精确一致；资源错误、context loss、跨 producer 结果发布和调用者 position/limit/mark 由 CPU 测试覆盖。每次读回最多 16 MiB，共享临时池有限；现阶段要求行字节数四字节对齐，缺 host 明确拒绝。

Scene6 进一步运行至现有 SH baker 的“新 target 直接 draw 后读取”，录制器尚将其视为 unknown；正在区分 GPU-produced provenance 与完整初始化证明。未修改烘焙或 shader。普通全帧、两线程模式和 FPS 验收仍未完成。


随后补齐局部 atlas 的 raster-produced 采样语义：有效局部绘制可供旧 sampler 使用，未覆盖 texel 仍未定义，完整初始化位和 copy/load/局部 CPU patch 检查不变。生产者可先录后续批次，设备回放仍拒绝乱序及已取消写批；448 项独立 CPU 检查通过。Scene6 原生诊断因此继续到体积雾 compute，当前缺口为 SSBO/image/dispatch，见 `native-scene-raster.err.log`，尚无成功录制整帧。

GPU 缓冲后续整合使用同一执行 allocation，CPU revision 仅产生明确上传；GPU 写不触发旧 CPU 全量重传。SSBO block reflection 与实例属性别名 helper 的 CPU 测试各15项已通过，尚未代表实例化/compute渲染已接通。原生新增验证复用已有 VersionCompute shader，检查41→42及部分 CPU 写后43，shader保持不变。

计算路径集成检查点：核心851项通过；窗口测试子JVM两次启动崩溃后，单独运行通过7项计时测试及examples/Vulkan编译。后续neutral barrier和SSBO程序的数值seed修复通过471项独立检查，尚待整组合并回归。原生夹具揭示命令列表完成后discard会使旧uniform链误判取消，正在加入每批独立状态ticket，不能仅修改夹具避开回收。

Scene6当前录制推进到FXAA后处理，在注册绑定依赖时发现资源已请求销毁；整帧尚未通过。旧路径48帧重新采集并正常退出，frame47的GI pending为0、resident/published均为9。继续检查绑定状态的存活期，保留严格资源退休规则。现有543份shader/material哈希不变，未开展新的FPS验收。

每批稳定状态ticket现已接入uniform链，列表回收和复用不会修改旧批次结果；14项ticket测试、80项命令列表/执行器回归、475项独立集成检查通过。`native-compute-ticket`正常退出0：GPU计算读回42后，局部CPU更新只改第二个word，再计算读回[43,123,9,13]；image0与sampler0的图形结果也与direct及恢复direct逐字节相同。旧原生用例均通过。以上仍是阶段2的隔离编译验证，下一步是当前绑定资源寿命和完整Scene6回放。

最新统一检查点 `gradle-binding-failures.log` 通过883项核心测试、7项窗口计时测试及examples/Vulkan编译。已修复多槽位采样状态过早退休、共享Image换版传播和异常关闭/预算重试；现有通用retention规则不变。`native-binding-final`使用正式主class产物通过完整原生夹具，包括过滤负对照、旧draw保留旧像素及残留采样槽读取新像素。

Scene6纯Forward（GPUScene=false）已完成48帧，与direct的48帧原始RGBA全部逐字节一致，进程退出0；见`native-scene-forward-accepted`和对应`direct-comparison.json`。每次运行43个同步读回；光照图异步到齐后图像池约1973MiB并保持稳定，诊断默认预算调整为2048MiB，可配置16..8192MiB。IMAGE/GPU_IMAGE计数指同一共享池，不能相加。没有修改场景光照、贴图或shader来适配预算。

上述仍是同线程正确性。开启原基线GPUScene后，目前停在GPU实例属性共享存储接口；正在接入GPU顶点别名和间接绘制，尚未完成应用级双线程或新的FPS验收。543份shader/material哈希仍与基线相同。

### GPU Scene 与四路径同线程验收（2026-12-04）

已接通共享 GPU 实例属性、间接绘制及缓冲区完整更新产生的版本替换。静态 CPU 顶点内容按独立缓冲版本共享，Input 只保存布局和依赖；四个别名版本不再复制四份网格。保留64MiB顶点预算。Scene6的存活顶点数据在第47帧和第95帧均为23,876,316字节，407个版本。

`gradle-vertex-debug.log`通过924项core测试、22项窗口测试（计时7、debug回调生命周期15）以及examples/Vulkan编译。`native-binding-vertex-debug`使用统一主class产物通过原生夹具。543份shader/material与本轮`shader-baseline.json`全部一致。

Scene6保持原GPUScene设置，四条路径分别在独立进程运行direct和record各96帧。固定前48帧预热后，对第48～95帧逐字节比较：

| 路径 | 完全相同的帧 | 两侧进程退出 |
| --- | --- | --- |
| Forward | 48/48 | 0 / 0 |
| Deferred | 48/48 | 0 / 0 |
| TiledDeferredCPU | 48/48 | 0 / 0 |
| TiledDeferredGPU | 48/48 | 0 / 0 |

证据位于`build/rgi-execution-20261204/native-scene-<Path>-<Mode>-steady`及对应输出目录的`direct-comparison.json`。全部启动帧仍保留：较早测试的第3/4帧有GI发布0/1份的异步时机差异，不能声称这些启动帧也完全一致；未修改GI逻辑或配置来消除差异。debug回调现在明确持有、注销和释放，以上八次主class运行均正常退出，但还不代表全部resize/restart生命周期已覆盖。

这些结果仍属于阶段2。同线程诊断每帧等待GPU，不能用其运行时长评价帧率。普通应用的`Bypass=false`双线程、逐路径FPS验收、完整Vulkan后端尚未完成。下一步补齐录制中的资源删除和显式顶点预加载，再接窗口线程调度。

TestScene8也完成四路径的同样对照，各48/48帧一致、八次进程退出0，见`native-scene8-<Path>-<Mode>-warmup`。该场景旧路径第0帧为纯色，第1帧起有内容；诊断增加显式启动期内容检查配置，仍保存全部启动帧，比较阶段禁止纯色图。Scene6/8的第95帧也已人工查看。

资源删除与显式VB预加载的统一编译通过941项core及22项LWJGL测试。源删除只退休归属明确的录制版本，封存/GPU在途命令继续持有；FBO附件和GPU顶点别名保持独立所有权。未知ID=-1副本不会误删其他源，已有原生ID的跨模式删除明确拒绝。新原生预加载用例确认源变更/删除后仍渲染旧快照，再次显式上传得到新内容。首次整组运行暴露预加载误启全局FIFO的回归，已修复并增加独立版本乱序测试；`native-deletion-preload-fixed`隔离overlay整组通过。真正的原位纹理/SSBO写顺序规则未放宽。后续仍须统一重跑并接通异步诊断读回和窗口sRGB状态。

异步缓冲读回和主输出sRGB状态现已接通。`gradle-async-pool.log`通过972项core、22项窗口测试及examples/Vulkan编译；`native-async-pool`整组正常退出并通过原生对照。异步读回单独使用64MiB/1024票据池，每次范围最多16MiB，按三倍范围预留GPU副本、临时staging和CPU结果；同步读回保留原16请求上限。18票据测试覆盖多组HiZ诊断，以及取消、关闭、设备回收后的预算归零。生产者轮询不调用GL。

本批整合后再次运行Scene6四条录制路径，各96帧正常退出；预热后48帧与原direct基线全部逐字节一致。543份shader/material哈希不变。GPU计时helper及typed命令已有CPU覆盖，实际Backend/Playback接线仍待完成；应用级双线程、FPS、窗口完整生命周期和Vulkan验收仍未完成。

GPU计时现已接入Backend/Session/Playback。生产者仅访问虚拟任务和已发布CPU结果；设备通过typed begin/end命令创建执行query，并在安全边界非阻塞轮询。query结果可用前由helper继续持有和计费，CPU回放完成及GPU fence完成均不会被误当成计时结果可用。关闭会收回延期query，context loss只放弃旧名字；新增取消活动录制后关闭的回归。

SDSM录制适配已通过986项core、22项窗口测试及原生direct/replay对照。矩阵/标量/深度版本被冻结，首次阻塞结果经有界前缀提交和显式GL刷新等待，后续设备泵非阻塞发布结果。原拟合shader保持不变；当前录制器只支持单采样深度，多重采样明确拒绝。原生退出发现旧ComputeShader/ShaderStorageBufferObject手动删除后未注销NativeObjectManager，已只修复低层对象生命周期；`native-sdsm-flush`正常退出并通过整组夹具。

阶段3已开始整场景两线程诊断：`TestRGISceneRecording`增加`rgi.scene.threaded=true`，场景更新和FrameGraph回调归`RGI GameThread`，持有GL上下文的`jME3 Main`执行命令。两侧使用独立Renderer；场景线程守卫继续开启，通过启动期静止边界显式交接。四条Scene6路径各96帧正常退出，预热后各48/48帧与direct完全一致，证据为`native-scene-<Path>-threaded-steady`及comparison JSON。

此诊断关闭输入、初始化仍始于设备线程、每帧等待读回，尚未实现通用AppSettings Bypass=false、窗口输入/resize/HDR生命周期和帧间重叠，也不能用于FPS验收。后续继续完成通用应用执行宿主和有界GPU在途帧调度。

`gradle-profiling-cancel.log`通过983项core及22项LWJGL测试和examples/Vulkan编译。此前测试子JVM的0xC0000005启动失败日志保留。`native-profiling-integration`正常退出，计时绘制与direct像素完全一致，并读到2720ns的有效结果；这是接口正确性结果，不能当作性能验收。四条Scene6录制路径再次运行96帧，预热后各48/48帧相同。后续仍为SDSM及真正应用级两线程接入。


## 2026-12-07：长 Pass 续录与计时器干扰复核

实验选项 parallelPasses 下，已知短 Pass 突然增长时，现在会在 Draw／包容量阈值发布已有批次，并用 LOAD 保留颜色、深度和模板附件后继续录制。续录恢复管线、描述符、顶点／索引、viewport 和 scissor；GPU 执行顺序不变。此改动不并行执行 FrameGraph Java 回调。

TestRGIParallelPasses 加 -Drgi.growingPassDraws=70000 验证增长边界；TestRGIParallelRecording 加 -Drgi.parallel.growingPasses=true，以及可选 -Drgi.parallel.depth=true，分别检查透明与深度。32 帧增长用例、0／1／2／4 worker 的增长当帧和最终帧像素通过。497 项选定单元回归通过。已有 Lighting／Environment／Deferred 的跨 API 差异仍在，未宣称完整画面验收。

性能夹具新增 -DgpuTiming=false，默认 true 保持历史行为。此前“无 CPU 采样”的 FPS 仍包含每帧 GPU 时间戳，Vulkan 会因此拆分命令段。后续同时保留：两端都启用查询的 GPU 分项诊断、两端都禁用查询的吞吐对照；禁止跨两种设置比较。八轮对照中，启用查询 GL1011.963／VK938.201FPS，禁用查询 GL997.188／VK968.677FPS；同后端像素未改变。数据见 validation/2026-12-07-query-overhead-ab.json。查询解释了部分差异，不能据此宣布 Vulkan >= OpenGL。

## 2026-12-07：默认配置、移动相机与视口修复

`recordingThreads` 默认2、`recordingBatchDraws` 默认512。`parallelPasses` 现已按用户要求默认true。
`reusePassCommands`、`reusePassDispatch`、`submitOnWorker` 仍默认false。
历史测试启用全部四项的性能不能标作当前默认配置成绩。它们独立于 RGIThread；
本轮两端都使用 RGIBypass=true。

实验配置须在创建设备前设置；恢复时关闭设备、清除属性，再创建设备：

```java
// 第一步：在创建设备前选择后端原生 Pass 录制实验。
System.setProperty("jme.vulkan.recordingThreads", "2");
System.setProperty("jme.vulkan.parallelPasses", "true");
System.setProperty("jme.vulkan.reusePassCommands", "true");
System.setProperty("jme.vulkan.reusePassDispatch", "true");
System.setProperty("jme.vulkan.submitOnWorker", "true");
// 第二步：创建设备并在所属线程使用；FrameGraph 回调仍归 GameThread。
// 第三步：关闭设备后，清除以上四项属性以恢复默认（parallelPasses 恢复true），再创建设备。
System.clearProperty("jme.vulkan.parallelPasses");
System.clearProperty("jme.vulkan.reusePassCommands");
System.clearProperty("jme.vulkan.reusePassDispatch");
System.clearProperty("jme.vulkan.submitOnWorker");
```

FrameGraph 提前收集各 Pass 实例的稳定 Draw 列表，再并行准备动态数据和录制，
按用户最新要求后置，见根目录代办.md。当前后端原生命令批次并行不等同于该改造。

Scene6 Forward，640×360离屏，移动振幅0.125，预热8000帧、采样10000帧，
两端gpuTiming=false，VK启用上述四项实验，交错对照结果：

| 路径 | 汇总FPS | 平均帧时间 |
| --- | ---: | ---: |
| OpenGL | 973.237 | 1.027499ms |
| Vulkan基准 | 858.842 | 1.164358ms |
| Vulkan参数版本亲和实验 | 840.243 | 1.190131ms |

参数版本亲和实验没有收益，已撤回，原始数据保存在
validation/2026-12-07-parameter-slot-affinity-ab.json。
同后端图像与原参考逐字节一致；跨API差异仍未解决。
这不是窗口呈现验收，也不代表432个现有main入口候选已经逐项验收。

新增连续参数更新用例还发现旧有的目标切换视口问题：VK读取新目标时沿用了
之前的局部viewport。现在切换或重建目标恢复全目标viewport；重复绑定同一目标
及复制帧缓冲保留调用者viewport，与GL一致。保留该修复，未修改材质shader。
TestRGIRetainedPasses的24帧、同目标绑定和复制后的局部读回，在0/1/2/4worker
下均符合GL和CPU预期。恢复版本独立编译及497项定向单元测试通过；原生资源、
计算、复制、间接绘制、退休测试通过。Lighting与Environment的144份捕获分别
保持旧后端结果，其中2帧／3帧跨API不一致；Deferred/Tiled的1像素1量化步差异
也仍存在，不能把这些已知失败记为画面一致验收通过。

## 2026-12-07：主动参数更新与通用原生 Pass 录制

稳定材质参数不再每 Draw 比较颜色、矩阵或数组内容。setter 和显式
`MatParam.markValueUpdated()` 通知依赖记录；只有收到变更、参数替换或映射改变时
才核对是否需要重建，包括临时绑定后恢复相同值的情况。静默修改已绑定的可变值
不再受支持；getValue/getParamValue 仍可读取，修改后必须发布。

```java
// 第一步：绑定可变值。
ColorRGBA color = new ColorRGBA(1, 0, 0, 1);
material.setColor("Color", color);
// 第二步：修改后主动发布；不要只改 color.g 或数组元素。
color.g = 1;
material.getParam("Color").markValueUpdated();
// 或再次调用 material.setColor("Color", color)。
// 改变决定 shader define 的参数应使用 Material.setParam，更新 technique。
```

纹理采样 setter 和图像更新/销毁通知分别管理；GPU 在途资源与屏障仍独立保留。
原生 Pass 路由不按 Shadow/Velocity 名称限制，按目标和命令规模组织批次。
独立 Velocity Pass 走同一入口，但这不代表已完成各 FrameGraph Pass 的独立
高层 Draw 列表与并行准备；后者及共享 View UBO 仍是用户指定的后续优化。
默认开启只涉及 parallelPasses；原生命令缓冲跨帧复用仍需 reusePassCommands。
验证以 DEV_HANDOFF.md 中最新结果为准。

完整 Draw 记录现在将已捕获的顶点缓冲和材质输入放入同一个失效组。
在下一次消费前，网格更新与多个材质参数修改只设置一次待处理状态；setter 不进行重建。
消费时使用当前网格与材质统一重建，随后稳定帧继续复用。几何体更换 mesh/material、
LOD 或输入成员变化仍在选择记录时确认；GPU 句柄、读写顺序和在途生命周期单独管理。
同一帧中若已绘制后再次修改并再次绘制，第二次绘制必须消费新状态，不能用帧号吞掉修改。

验证入口 TestRGIRetainedGeometry：第18帧同时发布顶点和三个材质修改，断言只捕获一条
新 Draw，第19帧断言零次重建，逐帧对比 GL/VK 像素。单独运行 recordingThreads=0/2；
关闭早期缓存可传 --ordinary 对照。505项所选单元测试通过；详细性能结果另行记录。


### Material input notification follow-up (2026-12-08)

The Vulkan retained path shares captured material inputs among compatible Draw
records. Named binding notifications survive temporary MatParam replacement;
Material-owned setters publish through these stable bindings. Standalone/foreign
MatParams keep independent trackers. Cloning and detachment do not share ownership.
In-place color/matrix/array writes still require setter or markValueUpdated.

Changes are queued once per captured parameter before consumption, with storage
reserved when capturing the input set. This is a material-input queue, not a
scene-wide dirty-object scheduler. A single Draw consumes geometry and material
edits together; resource stamps avoid revalidating vertices after material-only
changes. GPU read/write ordering and in-flight lifetime checks remain required.

The queue-only VulkanInputBurstBenchmark reports zero warmed allocation for the
3200-Draw mutation fixture. It does not measure full Draw rebuild/upload hitches.
The Scene6 moving-camera notification candidates still fail performance acceptance;
see DEV_HANDOFF.md and the per-round validation JSON, rather than assuming reduced
checks already imply a speedup. No authored shader or protected lighting algorithm
was changed.

### v17 unchanged material input fast path (2026-12-08, validation pending)

Stable Vulkan material input snapshots now return their last result until explicit
parameter, mapping or sampler publication; native image changes retain an atomic
validity signal. ListMap aggregate notifications also announce mutable-view escape,
which retains the legacy fallback. Rejected snapshots acknowledge consumption so
a subsequent restore is observable. This removes repeated map/version/content work
for unchanged material inputs, not every Draw shader/layout/Pass guard. The separate
Draw queue trial was set aside by the user after its unsuccessful A/B; its code is
preserved in build diagnostics rather than enabled in production. No shader logic
or protected lighting algorithm changed. FPS acceptance remains pending.

### Tracked declaration metadata (2026-12-08)

Use TechniqueDef.getShaderProgramNamesView(), getShaderProgramLanguagesView(),
and getWorldBindingsView() for read-only inspection; Shader.getBoundUniformsView()
provides the equivalent bound-uniform membership view. These views retain layout
tracking. Legacy mutable getters remain available, but exposing one makes that
object use compatibility membership checks. Parameter values still update normally.
The Vulkan retained path reuses stable declaration/automatic-input selections by
revision; it does not freeze lighting, matrices, or GPU synchronization. This is
independent of the deferred shared View UBO/FrameGraph preparation redesign.
523 selected tests passed; the v18 throughput round had substantial baseline drift
and is not performance acceptance. See DEV_HANDOFF.md and the v18 JSON report.
