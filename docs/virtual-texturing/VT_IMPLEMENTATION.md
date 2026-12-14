# VT 开发与验收记录

## 2026-12-14 已加载场景首次启用 VT

`VirtualTextureAppState` 在完整纹理可用时自动异步准备页包。底层可在渲染线程调用一次 `beginDiscovery(scene, catalog)`，逐帧检查 `finishDiscovery()`，成功后再 `attach(viewPort)`。取消时调用 `close()`。同步 `discover` 和依赖粗略占位图的 J3O 仍会等待。兼容的完整 GPU Scene 批次复用网格，局部替换或不兼容时仍重建。

Windows RTX 5080，1600×900 窗口，Sponza，TiledDeferredGPU，GPU Scene。以 `9a3c6a767` 为基线，`tools/vt/measure.py` 使用 `--mode compute --pool-side 32 --first-use --warmup 650 --samples 3000`，新版加 `--async-discovery`。ABBA 顺序，每版两次。Vulkan 两版均预热匹配的 13 个 PSO。单位 ms。

| 后端与版本 | CPU 提交 / GPU / 呈现中位数（两次范围） | 整帧 P95 / P99 | 最慢帧 | 请求至首个 VT 帧完成 |
|---|---|---|---|---|
| Vulkan 旧 | 0.545–0.575 / 0.436–0.437 / 0.100–0.107 | 1.85–1.97 / 3.10–3.26 | 339–341 | 483–503 |
| Vulkan 新 | 0.545–0.571 / 0.436–0.437 / 0.102–0.109 | 1.85–1.86 / 2.86–2.89 | 46–52 | 188–196 |
| OpenGL 旧 | 0.761–0.796 / 0.640–0.641 / 0.144–0.155 | 2.02–2.23 / 3.37–3.49 | 335–375 | 424–464 |
| OpenGL 新 | 0.767–0.790 / 0.642 / 0.035–0.146 | 1.94–2.15 / 2.87–3.05 | 51–52 | 200–202 |

新版转向和瞬移 P99 均低于 1.70 ms。开启 VT 的最终截图最大通道差 2/255。未预热的 Vulkan 采集仍有 2530 ms 长帧，着色器变更后应重新采集匹配的 PSO。初测另有 1109 和 2360 ms 异常，统一缓冲日志后未复现，原因未证实。

关闭 VT 固定机位，两个后端各自截图一致。预热 2000 帧、采样 6000 帧时 OpenGL 1865.50 → 1906.66 FPS，Vulkan 1857.63 → 1822.50 FPS。Vulkan 反向 BAAB 预热 5000 帧、采样 18000 帧后为 1991.32 → 1984.31 FPS。长测差约 7 FPS，尚不能保证每轮均在 ±10 FPS。90 项定向测试通过，两个后端 TestVirtualWorld 统一 64 页边长切换跑完 1100 帧，失败页为零。真实大世界、整机冷启动和其他显卡仍待验证。

## 2026-12-14 项目级 VT、地形流送和非 VT 深度预绘制

配套实现为引擎 `1abc6184726f` 和 SDK `674b76b7b24d`。

### 配置与使用

1. 加入 `jme3-virtual-texturing`，保留其 `META-INF/services` 注册文件。在 SDK 的项目属性 → Build → Virtual Textures 启用，或在资源根目录的 `VT/project.properties` 写入 `enabled=true`。默认关闭。启用后在 `simpleInitApp` 之前创建 `VirtualTextureAppState`。也可在加载场景前显式挂载，无需修改 AppSettings。
2. 通过 `assetManager.loadModel("Scenes/World.j3o")` 正常加载并挂入场景。SceneComposer 的 Game virtual textures 可随 J3O 保存为继承、开或关，预览开关独立。如果只由 J3O 启用，第一次读取场景时已加载常规纹理。项目启用或提前挂载 AppState 才能在首次加载时使用粗略占位图。
3. 后台加载结束后，在渲染线程的帧间调用 `stateManager.getState(VirtualTextureAppState.class)`。存在时调用 `setEnabled(false)` 可恢复完整纹理，恢复可能触发同步读盘。运行时显式关闭后不会由场景强制重开。可在停用期间改页池、预算、反馈和偏移设置，再用 `setEnabled(true)` 恢复。
4. 单页有效边长可选 64、128、256，默认 128，四周各留 4 像素。Apply 在边长变化时从源文件重建已有 DDS 和光照图页包，准备好后才更新配置，错误时尝试回滚。重启活动预览或游戏以使用新包。v3 包记录边长，旧版按 128 读取。`poolSide=32` 表示一个池有 32×32 个物理槽。材质纹理槽按采样输入命名，与页数无关。
5. `lodBias` 默认 0，独立于打包尺寸。原来反馈缓冲若每边只有屏幕的 1/16，相邻片元的 UV 差会放大约 16 倍，估计的 mip 偏粗 4 级。全分辨率导数没有这项偏差，再加 −4 会请求过细页。可按项目调整，修改偏移无需重建。
6. 五种内置地形材质都有可见的 VT 声明。地形编辑器 RVT / AVT 选择归一化的颜色槽。独立投影源提供运行时页，留空使用磁盘页。AVT 可叠加，按相机调整优先级和有效分辨率。保存 J3O 后重启预览。当前限定以原点为中心的 XZ 正方形，U 沿 +X，V 沿 −Z。反馈仍预留完整逻辑地址范围，非完整稀疏虚拟地址空间。高级 PBR 纹理数组支持有来源记录的层，不满足条件时保留常驻数组。
7. 非 VT 视口可用 `viewPort.setDepthPrePassMode(DepthPrePassMode.OpaqueAndMasked)`，默认 Disabled。传 `null` 恢复自动选择。预绘制成功覆盖的绘制使用 Equal 和只读深度，`SceneDepthTests.glsllib` 在支持时开启提前片元测试。保留颜色阶段的 Alpha 裁剪以处理共面重叠。预绘制写深度时仍按实际覆盖裁剪。

### 验证边界与帧时间

Windows、RTX 5080、JDK 25、1600×900 可见窗口。按路线图 P0 分开计量 CPU 提交、GPU 执行、最终呈现，单位 ms。87 项定向测试通过。两后端通过 TestDepthPrePass 五模式和 TestDepthMaterialInputs 的 Forward、TiledDeferredGPU 验证。关闭 VT 的 Masked 变体在预绘制后同时包含提前测试和裁剪。检查了 OpenGL 提交源码与 Vulkan SPIR-V 的 `EarlyFragmentTests` 和 `OpKill`。独立 DXC 示例验证了 `[earlydepthstencil]` 和 `clip` 的 DXIL 与 SPIR-V 编译，未运行 DirectX。

Sponza、TiledDeferredGPU、GPU Scene、固定机位、关闭 VT。每组预热 1200 帧、测量 3000 帧。同一后端三组截图逐字节一致。预绘制的主要收益在减少后续着色。单独加显式提前测试前后，GPU 帧中位数接近。每种配置只跑一轮，不能据此认定 ±10 FPS 稳定达标。

| 后端与预绘制 | CPU / GPU / 呈现中位数 | 整帧 P95 / P99 | 另测预绘制 / GBuffer GPU 均值 |
|---|---|---|---|
| OpenGL 关闭 | 0.4352 / 0.4457 / 0.0282 | 0.7853 / 1.0173 | — / 0.2691 |
| OpenGL 原有 | 0.4805 / 0.3643 / 0.0408 | 1.0849 / 1.5443 | 0.0745 / 0.1554 |
| OpenGL 显式提前测试 | 0.4455 / 0.3645 / 0.0258 | 0.7076 / 0.9383 | 0.0744 / 0.1575 |
| Vulkan 关闭 | 0.3301 / 0.4556 / 0.0890 | 0.7649 / 1.0157 | — / 0.2156 |
| Vulkan 原有 | 0.3857 / 0.3745 / 0.0973 | 1.0209 / 1.3512 | 0.0300 / 0.1147 |
| Vulkan 显式提前测试 | 0.3619 / 0.3754 / 0.0895 | 0.8206 / 1.1314 | 0.0293 / 0.1113 |

`jme3test.texture.TestVirtualWorld` 生成 4 km × 4 km 场景，包含 64 张 BC3 纹理、建筑、植被和 7 块地形。64、128、256 页在两后端均完成转向、瞬移和关闭再开启，71 个材质、65 个页源、1 块自适应地表，报告失败数为 0。最终着色器调整后复跑了 64。修复 `Encode.comp` 局部变量遮蔽输出数组导致的 PreFrame 编译失败后，TestVirtualTerrain 缩放测试两后端分别 239、242 次 GPU 复制，页面回读与失败均为 0。

以下为合成场景 64 页、32×32 池，`tools/vt/measure.py` 采用 `--world --prewarm-route --pool-side 32 --warmup 650 --samples 2400`，预热路线再清除细页。`--direct-io` 为诊断程序使用对齐读绕过系统页包文件缓存，不能覆盖整机重启或 SSD 控制器缓存。

| 后端 | CPU / GPU / 呈现中位数 | 细页冷启动 P95 / P99 | 快速转向 P95 / P99 | 瞬移 P95 / P99 |
|---|---|---|---|---|
| OpenGL | 0.9617 / 0.5608 / 0.0334 | 1.6356 / 2.1759 | 1.8590 / 2.2080 | 1.6565 / 2.1416 |
| Vulkan | 0.9689 / 0.6024 / 0.1105 | 1.9073 / 2.2628 | 1.9660 / 2.4243 | 1.7776 / 2.0550 |
| OpenGL 直接读 | 1.0356 / 0.5529 / 0.0359 | 1.6831 / 2.0917 | 2.1948 / 2.6724 | 1.6952 / 2.1812 |
| Vulkan 直接读 | 1.1018 / 0.5931 / 0.1280 | 1.9832 / 2.4440 | 2.0615 / 2.5907 | 2.3530 / 2.6774 |

### 未解决的性能问题

- 首次遇到渲染变体会出现长帧。另测 16×16 池，未预热路线时 OpenGL、Vulkan 最长分别 88、4305 ms，预热后为 9.21、9.98 ms。关闭 VT 的未预热路线也有长帧。
- 按 [PSO 使用说明](../RGI_PSO_USAGE.md) 先采集再加载。Sponza 两轮 Vulkan 预热 13 个 PSO，首次材质激活帧从 2503/2506 降到 112/124 ms，峰值转移到资源发现的 333/346 ms。诊断选项 `--prevalidate` 将哈希校验前移，峰值仍有 154–157 ms。实际游戏需配置采集与预热。合成场景还有一次图形管线未命中，最长帧仍约 478–490 ms。该场景首次启用对比中有 3 个通道值差异超过 2/255，最大 25/255，仍需定位。
- Sponza 两后端各跑两轮原策略、跨帧频率及稀疏计数，共 12 轮。OpenGL P99 分别为 2.051/1.906、1.936/1.811、1.998/1.939 ms。Vulkan 分别为 1.843/1.624、1.642/1.658、1.986/1.647 ms。Vulkan 每轮上传 2708 页，OpenGL 原策略约 14663 页。未见跨后端稳定收益，保留原策略。P1 的 OpenGL 上传和淘汰差异、P2 的 LRU 与调度线程分工仍待处理。
- SDK 仅做定向编译和独立 OpenGL/AWT 预览验证。完整 IDE 的项目 Apply、保存重开、部署和真实项目压力测试、整机冷启动、其他显卡仍待验收。

更新于 2026-12-14。深度提交优化使用引擎 `1e594b88bfba`、SDK `cb1e44016de0`。第三轮配套实现为引擎 `87afb0d19901`、SDK `cb1e44016de0`。第二轮为引擎 `dcc6a2fc76fe`、SDK `747d015b2212`。第一轮为引擎 `e756264ba8e2`、SDK `d223e146042f`。引擎对照基线 `eeb90a6b69b7`，SDK 基线 `0a2faed44991`。原计划见 [VT 讨论](VT_DISCUSSION_2026-11-25.md)。

## 2026-12-14 深度提交、页池调度与延迟法线复用

本轮实现为引擎 `2a1494ca3cfb`，沿用 SDK 实现 `72ab29045f7d`。

本轮对照引擎 `93926a0b90cd`。进度为 P1 主体已实现，P2 部分完成，P3 只完成本机的部分验收。

### 实现范围

- 引擎 `f86355c123a8` 按着色器实际依赖复用深度绘制输入，保留完整 Draw 记录复用。无法追踪的输入继续常规绘制。可用 `-Djme.vulkan.reuseDepthInputs=false` 关闭本轮优化。576 个绘制的裁剪和顶点偏移用例中，Vulkan 深度 CPU 均值由 0.7541 降到 0.6927 ms，GPU 由 0.03969 变为 0.03972 ms，截图一致。修正两处缓冲分配后，600 帧复测未再发生此前的释放错误。
- 工作线程整理近期反馈、扩展采样组并优先请求粗页。渲染线程先更新已驻留页的使用记录，再按可用槽和未完成请求限制新请求。实际读盘异步执行。观察 `evictions`、`deferredAdmissions` 和 `noUploadSlot` 可区分淘汰、延迟接纳及上传时无可用槽。
- 14 个标准槽之外，可在 `discover` 前调用 `registerSlot("SurfaceTex", "PageInfo")`。需要保留普通纹理供裁剪时，可用第三个参数单独指定图集槽。显式声明见示例 `MatDefs/VirtualTexture/Custom.j3md` 和 `Custom.frag`。
- `FilterPostProcessor.setUseDeferredNormals(true)` 允许在 GBuffer 有效期内按 Lighting、PBRLighting 的布局解码视空间法线，供多个滤镜复用。法线贴图会改变着色法线，因此默认关闭。混合覆盖、无对应解码器、MSAA 等情况回退。自定义着色模型仍需相应解码支持。

### 本机对照

Windows、RTX 5080、JDK 25、1600×900 可见窗口。Sponza、TiledDeferredGPU、GPU Scene，使用同一份 DDS 测试资产。以下均为旧版 → 本轮。CPU 提交、GPU 执行、最终呈现分别计时，不能直接相加。

关闭 VT，固定机位，每轮预热 2000 帧、采集 6000 帧，按旧新新旧顺序运行。用总帧数除以总时间，OpenGL 为 1885.85 → 1890.46 FPS，Vulkan 为 1953.06 → 1947.52 FPS。各后端的四次截图按字节相同。合并结果在 ±10 FPS 内，OpenGL 单轮呈现中位数在 0.0274 至 0.1277 ms 间波动，单轮差异不能保证在范围内。

开启 VT，`tools/vt/measure.py --mode compute --pool-side 32 --warmup 650 --samples 3000`，清空细页，保留系统文件缓存。三段耗时为整帧 P95/P99，单位 ms。

| 后端 | CPU / GPU / 呈现中位数 | 细页冷启动 | 快速转向 | 瞬移 |
|---|---|---|---|---|
| OpenGL | 0.7728 / 0.5357 / 0.1362 → 0.7218 / 0.5372 / 0.0321 | 1.5207 / 1.9399 → 1.2961 / 1.7088 | 1.5151 / 1.8749 → 1.2069 / 1.5212 | 1.2668 / 1.6294 → 1.1755 / 1.5893 |
| Vulkan | 0.5141 / 0.4351 / 0.0957 → 0.5193 / 0.4455 / 0.0973 | 1.1450 / 1.5712 → 1.1894 / 1.4793 | 1.1045 / 1.3986 → 1.1460 / 1.4863 | 1.1061 / 1.5289 → 1.1223 / 1.5948 |

32×32 页池最终截图同后端最大差异为 2/255。OpenGL 上传页数 16241 → 14823，Vulkan 为 2708 → 2708。本轮淘汰分别为 11514 和 125。改用 48×48 后两者均无淘汰。16×16 过载时瞬移后清晰度仍会波动。两后端需求量差异尚未完全解释。另一次 Vulkan 长帧为 10.5591 ms，同帧呈现耗时 9.4717 ms。

单独加 `--first-use`，将发现和启用计入采样。OpenGL 峰值 347.6 → 333.7 ms，Vulkan 峰值 2633.6 → 2569.0 ms。新版 Vulkan 第 10 帧 CPU 2567.8 ms，GPU 0.619 ms。两版都有明显停顿。应继续拆分资产发现、页池创建、首次材质激活及管线创建的耗时。现阶段尽量将首次启用安排在加载阶段。

### 已验证和待办

- OpenGL 和 Vulkan 均跑过 TestDepthMaterialInputs、五模式 TestDepthPrePass、TestDeferredNormals、自定义槽的原始及计算压缩反馈、分批覆盖和 TestVirtualTerrain 缩放测试。平面法线测试输出一致。65536 虚拟分辨率的地形测试两端各 239 次 GPU 复制，失败 0 次。
- 选定的引擎测试 351 项通过 349 项。基线也在 `OpaqueComparatorTest.testSortByShaderDefines` 和 `testSortByAll` 的相同行失败。排除整个五项测试类后复测 346 项全部通过。
- 待开发或继续优化的部分包括首次启用长帧、小池恢复、OpenGL 页面周转量、LRU 更新及 I/O 分发进一步异步化、自定义着色模型的法线解码。独立反馈生成 Pass 暂不计划，独立计算队列继续暂缓。
- 大世界、操作系统冷缓存、其他显卡及 SDK 实机联调待验收。本轮未构建或启动 SDK。

## 2026-12-14 材质直接声明 VT 与地形接收 GI

配套实现为引擎 `f740689cf136`、SDK `72ab29045f7d`。本轮对照引擎为 `e01f34d24032`。

### 阅读与接入

1. 查看 `Common/MatDefs/Light/PBRLighting.j3md` 的 MaterialParameters 和每个相关 Technique 的 Defines。`VtTable` 驱动 `VT_ENABLED`，`VtBaseColorMap` 驱动 `VT_BaseColorMap`。在 PBRLighting.frag 开头导入 `Common/ShaderLib/VirtualTexture.glsllib`。实际颜色采样见 `Common/ShaderLib/module/pbrlighting/PBRLightingUtils.glsllib`，静态 GI 采样见 `Common/ShaderLib/GI/ProbeSampling.glsllib`。两个宏同时成立才使用对应槽位的 VT 采样，否则使用原采样。
2. 内置接入覆盖 PBRLighting、Lighting、Unshaded、Terrain。自定义材质按 `VirtualTextures.supports` 声明同类型参数，在使用该纹理的颜色技术里接入相同宏和采样。标准槽名共 14 个，详见 `VirtualTextures.SLOTS`。颜色贴图需要 `VtMaskedPages`，静态 GI 需要 `VtIndirectPages`。深度和阴影继续用常驻透明度。自定义位移和裁剪也要同步到 SceneDepth。只声明参数无法改变采样行为。
3. J3M 继续引用原始资源。会话在加载时发现页包，帧边界在渲染线程绑定同一 MaterialDef 的临时材质实例，暂停或关闭时恢复原实例。不要手填 Vt 参数。无会话时没有反馈、页表查询或流送。采样库随 core 打包，流送和 Compute 程序仍由可选模块提供。Gradle 不再生成第二套材质，性能工具也通过显式的 VtFeedbackFrames 参数进行定机位诊断。自定义 ShadingModelId 的组装逻辑保持原样。

### 地形验证

运行 `jme3test.terrain.TestTerrainDepthGi`，加 `-Dverify=true` 自动验证，加 `-Dvulkan=true` 使用 Vulkan。再加 `-DsingleGrid=true -DmultiPass=true` 验证单网格与多遍照明。两后端两种配置均通过。样例关闭 GPU Scene 以检查逐物体技术和宏，使用五个 TerrainQuad 和局部反射探针，检查像素、首层挖洞、深度只读复用、天空遮挡、半分辨率与回退。

- Terrain、HeightBasedTerrain 保留原有底色并叠加间接光。TerrainLighting、PBRTerrain、AdvancedPBRTerrain 使用各自的光照模型。首层挖洞的 PBR 地形建议显式调用 `setOpaqueMasked(true)`，便于区分 MaskedOnly 和 OpaqueOnly。
- Forward 在材质中求值。Deferred、TiledDeferredCPU、TiledDeferredGPU 在加入反射探针前后均有 5 个动态接收者使用 DeferredLighting，镜面局部反射单独处理。单网格忽略未采样的元数据占位纹理。不同的有效探针数据、静态光照贴图、强制关闭延迟 GI 等仍遵守各自的路径。
- OpenGL 和 Vulkan 分别跑通三纹理 PBR、Lighting、Unshaded 和可调整分辨率的 Terrain VT 示例，8 次均无页加载失败。另验证了固定机位停止反馈和材质定义换路径的情况。274 项定向自动化测试通过。未构建或启动 SDK，未验证移动端。

### Windows 窗口性能

1600×900 窗口，Sponza.gltf 副本，TiledDeferredGPU，GPU Scene 25 批。基线在独立类路径优先加载旧实现和旧着色资源。CPU 提交、GPU 渲染、呈现调用耗时取中位数，独立计量，单位均为 ms。未锁定前台活动和浏览器负载。

关闭 VT，预热 650 帧，按新版、旧版、旧版、新版各 12000 帧，合并每版的原始样本。OpenGL 另按旧版、新版、新版、旧版延长到预热 4000 帧、采集 24000 帧。全部对照的最终 RGBA8 在同一后端逐字节一致。

| 后端与采样 | 版本 | FPS | CPU | GPU | 呈现 | 整帧 P95 / P99 |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| Vulkan 2×12000 | 旧 | 1896.49 | 0.3161 | 0.44886 | 0.0864 | 0.7677 / 1.0689 |
| Vulkan 2×12000 | 新 | 1904.85 | 0.3160 | 0.44915 | 0.0868 | 0.7465 / 0.9889 |
| OpenGL 2×12000 | 旧 | 1825.94 | 0.3527 | 0.44394 | 0.1255 | 0.7418 / 1.0829 |
| OpenGL 2×12000 | 新 | 1769.39 | 0.3644 | 0.44419 | 0.1261 | 0.8055 / 1.2203 |
| OpenGL 2×24000 | 旧 | 2011.19 | 0.3310 | 0.44354 | 0.1210 | 0.6046 / 0.7907 |
| OpenGL 2×24000 | 新 | 2025.48 | 0.3921 | 0.44371 | 0.0343 | 0.6472 / 0.8771 |

Vulkan 合并差 +8.36 FPS。OpenGL 两组方向相反，延长预热的两次新版呈现中位数分别为 0.1199 和 0.0257 ms。GPU 中位数差均小于 0.001 ms，但无法确认 OpenGL 稳定在 ±10 FPS。后续可在前台及呈现状态一致时复测。

开启 VT，移动测试每版预热 650 帧，新版采集 2400 帧，16×16 页池，每帧最多上传 8 页，Compute 压缩反馈。冷缓存指页驻留初期，未清操作系统磁盘缓存。转向和瞬移按工具划分，瞬移不含最后 65 帧收敛期。

| 后端 | CPU / GPU / 呈现 | 冷缓存 P95 / P99 | 快速转向 P95 / P99 | 瞬移 P95 / P99 | 最长帧 |
| --- | ---: | ---: | ---: | ---: | ---: |
| OpenGL | 0.7247 / 0.5703 / 0.0323 | 1.4437 / 1.8333 | 1.2036 / 1.4003 | 1.1636 / 1.4221 | 6.1820 |
| Vulkan | 0.5801 / 0.4904 / 0.1011 | 1.4302 / 1.9258 | 1.2274 / 1.8172 | 1.2476 / 1.5843 | 6.4587 |

开启 VT，固定机位用 64×64 页池比对新旧最终帧。OpenGL 2400 帧对照有 2401 个通道值不同，Vulkan 12000 帧对照有 3030 个通道值不同，每张共 5760000 个通道值。两者最大绝对差均为 2/255，不能视为完全相同。

## 2026-12-14 Vulkan 深度提交复用与剩余工作

Vulkan 默认在 SceneDepth 选好着色器和渲染状态后检查实际使用的资源。标准绘制逻辑且只有自动绑定的输入时，跳过无关材质参数准备，复用现有管线、顶点输入、绑定及提交记录。相机、时间、变换、实例缓冲、间接命令和可见数量仍取当前值。首次编译、材质参数、纹理、存储资源或自定义逻辑依然走普通材质准备。没有增加材质名或植被判断，也没有开启全局绘制复用。

- 启动前设置 `-Djme.vulkan.reuseDepth=false` 可单独关闭优化，移除并重启恢复。对照入口为 `jme3test.texture.TestDepthPrePass`，使用 `-Dvulkan=true -Dverify=true`。
- `-Djme.vulkan.preparedDrawDiagnostics=true` 在退出时输出 `DEPTH_DRAWS`。计数分母仅包括走这条路径的准备记录，命中表示复用了原生提交，仍可更新动态参数。性能测试移除该选项。
- 上一版为 `2a77d5a21d24`。Windows RTX 5080，1600×900 窗口，Sponza，TiledDeferredGPU，VT 默认反馈和 OpaqueAndMasked，`tools/vt/measure.py` 使用 `--pool-side 32 --uploads 16`。固定机位另加 `--fixed`。下列长测各版本各两轮，按 ABBA 或 BAAB 顺序运行，每轮预热 4000 帧、采样 12000 帧。CPU 回调、GPU 渲染和呈现调用耗时取中位数，单位 ms，会重叠。FPS 按累计帧时间计算。

| 场景 | CPU | GPU | 呈现 | 整帧 P95 / P99 | FPS |
|---|---:|---:|---:|---:|---:|
| 固定，之前 | 0.3980 | 0.4408 | 0.0839 | 0.7296 / 0.9423 | 1692.8 |
| 固定，之后 | 0.3720 | 0.4417 | 0.0836 | 0.7111 / 0.9493 | 1751.8 |
| 移动，之前 | 0.4093 | 0.4351 | 0.0853 | 0.7967 / 1.0459 | 1663.5 |
| 移动，之后 | 0.3912 | 0.4335 | 0.0866 | 0.7986 / 1.0669 | 1673.4 |

| 移动阶段 | 原版 P95 / P99 | 本版 P95 / P99 |
|---|---:|---:|
| 冷细页 | 0.8463 / 1.1187 | 0.8292 / 1.1291 |
| 快速转向 | 0.8045 / 1.0454 | 0.8442 / 1.1153 |
| 瞬移 | 0.7264 / 0.9451 | 0.6986 / 0.9257 |

以上清空 VT 细页，未清操作系统文件缓存。短测预热 600、采样 2400 时固定视角两轮汇总 1287.1 → 1195.9 FPS，新版两轮分别为 1315.6 和 1096.1 FPS。吞吐和尾延迟受运行条件影响，不能保证每次都提速。固定长测截图最大通道差 1/255，移动结束截图 2/255，未逐帧对图。

独立分段诊断使用 `--fixed --passes --warmup 550 --samples 650`。ABBA 两轮分段均值取平均，DepthPrePass CPU 0.0921 → 0.0670，GPU 0.0295 → 0.0310，GBuffer CPU 0.1286 → 0.1365，GPU 0.1593 → 0.1621。每轮新路径 26949 次中 26927 次复用提交。开启 Hi-Z 和全局复用的单独对照最大通道差 1/255。五种模式均通过示例校验，覆盖 OpenGL 和 Vulkan 的 Forward、TiledDeferredGPU，以及后处理的开启和关闭。

关闭预绘制保留 VT，固定机位各一轮长测为 1580.4 → 1575.0 FPS。TestScene6 关闭 VT 和预绘制，三轮各预热 1600、采样 2600，累计 714.3 → 719.8 FPS，个别轮次差异超过 10，截图最大通道差 3/255。Forward 全局复用单测 948.4 → 955.2 FPS，前后完整记录命中 130868，序列命中 24928，提交构建 72。

### 当时待办（进展以本文顶部为准）

- 继续跟踪 Vulkan 快速转向 P99 与短测波动，复查 OpenGL 上传和淘汰量、瞬移长帧及开启 VT 时的局部过滤差异。复测首次编译、模式切换、系统冷盘、其他 GPU、实际大世界和完整 SDK 工程。另查 Vulkan 原有的直接缓冲释放警告。GBuffer 定义编号已修正，`TechniqueGiSpecularOcclusionTest` 的三项测试均通过。
- 当前只跳过无材质输入的深度准备。需要采样或材质参数的裁剪和顶点偏移仍按原逻辑处理。PBRTerrain 和 AdvancedPBRTerrain 已补上共用的首层挖洞覆盖判断与 SceneDepth。SDK 已有 IsOpaqueMasked 和 VT 预览，五种深度模式当前由 ViewPort 设置。
- VT 已移除材质路径限制，目前支持 14 个标准槽名，自定义槽名映射尚未实现。烘焙已能按 UV 分区，世界空间点位仍由调用方安排。预算只覆盖图集载荷，地形受预注册上限约束，混合粗页修改只在会话内有效。
- 后处理已经共享颜色、深度及兼容的法线。任意 GBuffer 的法线仍需按着色模型解码。独立反馈生成 Pass 暂不计划，单独计算队列已评估后暂缓。LRU 和最终 I/O 调度由渲染线程管理。

## 2026-12-14 第三轮，静态深度技术、流送和后处理

### 开关和材质

在渲染线程的帧边界设置视口。普通视口默认沿用旧流程，独立设置的 GPU Scene 遮挡开关仍有效。VT 替换生效时自动推荐 `OpaqueAndMasked`。显式模式优先，暂停、捕获、关闭 VT 不会改写应用选择。

```java
// 第一步，自动识别 AlphaDiscardThreshold。没有这个参数的自定义裁剪着色器可显式标记。
material.setOpaqueMasked(true);
// 第二步，显式选择模式。只有未混合且深度状态兼容的候选物体才会预绘制。
viewPort.setDepthPrePassMode(DepthPrePassMode.MaskedOnly);
// 第三步，关闭预绘制。恢复默认时将两个覆盖值分别设为 null。
viewPort.setDepthPrePassMode(DepthPrePassMode.Disabled);
viewPort.setDepthPrePassMode(null);
material.setOpaqueMasked(null);
```

| 模式 | 覆盖范围 |
|---|---|
| Disabled | 显式关闭视口预绘制和 GPU Scene 遮挡预绘制 |
| OccludersOnly | 复用已有的 GPU Scene 遮挡物列表、PreShadow 和 Hi-Z 流程 |
| OpaqueOnly | 普通不透明物体 |
| MaskedOnly | 未混合且有裁剪标记的物体 |
| OpaqueAndMasked | 上述两组 |

SDK 材质编辑器的 States 页提供 IsOpaqueMasked。Auto 在 j3m 里省略该字段，On 和 Off 为实例级声明，在 j3m、j3o 和克隆中保留。它只负责分组，不能替代片元着色器里的 discard。混合状态始终优先排除。

参与完整预绘制的材质直接在 j3md 中声明 `Technique SceneDepth`。渲染器不按材质路径匹配，也不在运行时注入技术。PBRLighting、Lighting、PreintegratedSkin、Unshaded、Terrain、HeightBasedTerrain、TerrainLighting、PBRTerrain、AdvancedPBRTerrain 和 FoliagePBRLighting 已声明。Foliage 的深度技术复用含风动、渐隐及裁剪的着色器，不套用阴影偏移。自定义模型参考 `jme3-examples/src/main/resources/MatDefs/Depth/WindCutout.j3md`，顶点偏移、时间、裁剪和实例参数须与着色一致。VT 变体原样保留深度技术，深度阶段使用常驻透明度。

无对应技术、设备不支持、非标准深度状态或带视差位移的裁剪等情况保留正常写深度。含特殊多层透明规则的 PBRTerrain 和 AdvancedPBRTerrain 未加通用深度技术，避免错误封洞。没有改动原有 PBR 颜色技术、Probe GI 和 Lightmap 着色器。

### 帧图和流送

- 完整预绘制可直接写入 GBuffer 的 Depth24 附件。多光照分组从同一深度复制。启用 GPU Scene Hi-Z 时先提交当前视锥结果，再由同一深度建立金字塔并剔除。延迟光照合并到输出深度，后续前向队列不能覆盖已合并深度。不兼容的前向目标保持正常深度写入。只有成功预绘制且目标匹配的绘制使用 Equal 和只读深度。
- 原有颜色通道仍写 VT 请求。支持的 VT 材质在深度只读且已匹配时可提前测试裁剪片元。共面、相等深度和多采样等情况不能保证每像素只执行一次。没有加入单独的反馈生成通道。
- P0/P1。三槽快照循环复用，按完成顺序非阻塞轮询。计算压缩开启时回读位图，否则回读原始标记。三批 CPU 缓冲在单个 VT 工作线程上解码、展开栈、去重并按粗到细排序。渲染线程每帧最多消费 8192 个请求，校验驻留、更新 LRU、决定实际 I/O 分发、提交局部上传并发布页表。I/O 线程读取和校验文件。没有把可变页池或 GPU 对象跨线程共享。
- P2/P3。Sponza 两种模式都是 103 个实例、25 批、1 次注册。VT 首次换材质累计构建 50 批，关闭时 25 批。没有复现先前的 0.047 ms 固定剔除增量，无法断言原因为剔除本身。优化了帧图访问合并，压缩后只读取位图，满槽时保留标记并跳过本轮反馈提交。
- P4 评估。Vulkan 现有单队列提交和完成序号需要一起维护。两端压缩约 0.01 ms，暂未拆独立计算队列，未改动 Vulkan 完整绘制记录复用。
- 旧式滤镜和帧图滤镜共用导入的颜色、原始深度和必要的 MSAA 解析。声明子通道输入和输出，FXAA 只采样颜色。SSAO 与 CartoonEdge 同尺寸时共用一次法线绘制，SSAO 可用 `setApproximateNormals(true)` 从深度重建。没有额外的 SSAO 场景深度绘制。不同模型的 GBuffer 编码并不统一，不能直接假设其为视空间法线。专用法线、物体辉光和滤镜自己的中间结果仍按需生成。

### Windows 实测

RTX 5080，1600×900 窗口。固定机位用 Sponza、TiledDeferredGPU、每池边长 32、每帧上传上限 16，预热 550 帧、采样 650 帧。以下为分析器末段的平均 GPU 毫秒。表中两种 VT 配置均开启反馈压缩，使用默认命中轮换。

| API / 配置 | CullAndCompact | 深度 | GBuffer | 光照 | VT 压缩 | VT 回读 |
|---|---:|---:|---:|---:|---:|---:|
| GL，关闭 VT | 0.1673 | — | 0.2681 | 0.0531 | — | — |
| GL，VT 无预绘制 | 0.1710 | — | 0.7645 | 0.0622 | 0.0120 | 0.0060 |
| GL，VT 自动 | 0.1677 | 0.0754 | 0.3142 | 0.0619 | 0.0119 | 0.0058 |
| Vulkan，关闭 VT | 0.1669 | — | 0.2241 | 0.0623 | — | — |
| Vulkan，VT 无预绘制 | 0.1664 | — | 0.4188 | 0.0635 | 0.0093 | 0.0057 |
| Vulkan，VT 自动 | 0.1642 | 0.0305 | 0.1665 | 0.0622 | 0.0093 | 0.0059 |

自动模式的深度 CPU 提交为 GL 0.2111 ms、Vulkan 0.0946 ms。回读 CPU 提交分别为 0.0780 和 0.0185 ms。两端 1191 次快照各复用 1189 次。与开启 VT 但禁用预绘制相比，自动模式和额外打开 Hi-Z 后截图的最大通道差都不超过 2/255。未压缩反馈另测单个 PBR 裁剪面片，MaskedOnly 对 Disabled 最大差 1/255。

运动测试仍用同一模型和上传预算，另开 `--sparse-hits`。预热 600 帧、采样 2400 帧。冷缓存只清细页，未清操作系统磁盘缓存。CPU、GPU 和呈现取中位数，尾延迟为整帧 P95/P99，单位 ms。这些时间可能重叠。呈现统计 OpenGL 交换和 Vulkan 呈现调用，不代表显示器扫描。

| API / 版本 | FPS | CPU | GPU | 呈现 | 冷细页 | 快速转向 | 瞬移 |
|---|---:|---:|---:|---:|---:|---:|---:|
| GL，对照 | 1101.83 | 0.781 | 0.716 | 0.034 | 1.471/1.928 | 1.413/1.821 | 1.238/1.493 |
| GL，自动 | 1090.05 | 0.788 | 0.489 | 0.035 | 1.386/1.799 | 1.434/1.798 | 1.301/1.646 |
| Vulkan，对照 | 932.78 | 0.675 | 0.555 | 0.105 | 1.766/2.428 | 1.695/2.091 | 1.317/1.615 |
| Vulkan，自动 | 1244.01 | 0.537 | 0.401 | 0.095 | 1.461/1.871 | 1.078/1.634 | 1.024/1.298 |

对照使用改动前保留的引擎包。GL 瞬移 P99 上升约 0.15 ms。两端均无页面失败，但运动测试 GL 累计上传 23038 页、Vulkan 2723 页，应继续分析驻留和淘汰压力。不能由静态 GBuffer 耗时推断全帧必然更快。

关闭 VT，交替运行改动前后 TestScene6，预热 1600 帧、采样 2600 帧。GL 四轮吞吐中位数 711.43 → 708.31 FPS，截图字节一致。第三轮新版本首个采样帧 CPU 91.19 ms、GPU 1.32 ms，复测首帧尖峰未重现。Vulkan 三轮中位数 687.23 → 692.98 FPS，个别轮次差异超过 10 FPS，截图最大通道差 3/255。独立复用用例 940.43 → 938.35 FPS，前后 retainedHits 130868、sequenceHits 24928、sequenceCaptures 4。

自动检查入口为 `jme3test.texture.TestDepthPrePass`。用 `-Dverify=true`，分别搭配 `-Dvulkan=true`、`-Dpath=TiledDeferredGPU`、`-Dpost=true` 完成 8 组。另测 TestVirtualTextures 的捕获、暂停和恢复，以及 TestVirtualTerrain。工具 `tools/vt/measure.py` 可传 `--prepass MaskedOnly` 或 `--hiz`，其余参数见脚本帮助。

## 2026-12-14 第二轮验证

以下为后续变更。第一轮结果留作对照。

- P1、P4。小于等于 262144 项时使用直接页表，更大时使用稀疏目录。帧图的 PreFrame 发布物理页池和页表，场景绘制声明采样依赖。可在注册前用 `shareBudget` 接入 `AtlasBudget`，由应用按 `SurfaceAttributeAtlas.getTextureBytes()` 登记表面卡片占用。只统计图集载荷。可用 `useBindless(true)` 请求常驻采样器或描述符索引，默认关闭。
- P3。片元着色器依据当前帧 UV 导数查页、回退、采样，按页号写 SSBO。反馈最多三批在途。后续帧消费已完成的快照。Compute 压缩仍在图形队列。默认命中轮换 8 相，挂接前可用 `vt.useSparseHits(true)` 改为 32 相，缺页仍为 4 相。高压力下稀疏反馈可能提前淘汰细小物体的页。
- P4。主 3DViewer 的 Post processing → Virtual textures (preview) 默认为关。只在绘制期间替换材质。独立 OpenGL 测试驻留 21 页，平均通道差 0.00481，材质和处理器均恢复。没有构建或启动 SDK。两个后端各用 50% 透明的单个 PBR 面片测了 Transparent 和 Translucent，均加载 73 页，无失败，和普通路径最大通道差 1。RGB 走 VT，Alpha 用原图。默认帧图中的 Translucent 在快照之后绘制，反馈留到下一次采集。
- P4。用 `bakeRegions` 对一个材质的 UV 范围自动分区，逐帧推进，捕获回调内锁定页。两个后端的 TestVirtualTextures 加 `-Dverify=true -DverifyCapture=true -DverifyBatches=true` 后，4K 样例分成 8 个区域，覆盖率 100%，两次六面校验相同。世界空间的烘焙点选择由调用方完成。
- P5。BC1、BC3、BC5 编码可从 GPU 缓冲直接写入物理页池。两个后端共 6 组运行的页面读回均为 0，异步反馈快照仍保留。后端不支持直接传输时回退异步暂存。
- P6、P7。TestVirtualTerrain 的 `-Dresize=true` 在预注册上限内切换 16K、32K、64K、16K，两个后端均生成 239 页。带 `-Dcoarse=terrain.dds -Deditable=true` 时，编辑覆盖相交的离线粗页和边界，按需重新绘制。两个后端均上传 222 页，含 140 次 GPU 直接拷贝。覆盖只在会话内有效，不改写原资产，根页使用常规 128 像素层。普通混合模式保持离线粗层不变。

### Windows P0 实测

RTX 5080，1600×900 窗口，Sponza，TiledDeferredGPU。固定视角 750 帧预热、900 帧采样，表内为分段分析器末段平均 GPU 毫秒。用 `--fixed --passes`，分别搭配 `--mode off`、默认参数、`--sparse-hits`、`--freeze-reports` 复测。最后一项只在测试目录覆盖着色器，等驻留稳定后暂停片元写反馈，仍执行压缩与回读。差值是路径估计，包含分支、编译和调度差别。

| 后端 | 普通 GBuffer | 默认 VT | 稀疏 VT | 暂停报告 | 默认 Compact / Readback |
|---|---:|---:|---:|---:|---:|
| OpenGL | 0.268445 | 0.730020 | 0.512718 | 0.462897 | 0.009347 / 0.005322 |
| Vulkan | 0.218460 | 0.377274 | 0.263501 | 0.252044 | 0.011997 / 0.006833 |

Vulkan 稀疏反馈对比普通路径，固定机位下 GPU 分段均值之和从 0.47436 增至 0.60196 ms。GBuffer 增加 0.04504，GPU Scene 的 CullAndCompact 增加 0.04738，VT/Compact 与 VT/Readback 合计 0.01858，其余净增约 0.01660 ms。GPU Scene 的差值是观测值，尚未证明由反馈引起。

同次分段中 CPU 侧 VT/Readback 0.10158 ms，PreFrame/VirtualTextures 0.06203，VT/Compact 0.00513。VulkanDrv.requestBufferReadback 每次创建独立快照并申请显存，完成后映射复制并延迟回收。需单独测量分配、回收、请求解码、驻留更新与上传成本，当前不能把整段时间都算给分配。分段分析器有额外开销，不能直接和无分析器的整帧中位数相加减。

移动基准独立运行，600 帧预热、2400 帧采样。CPU 提交、GPU 渲染和呈现列为各自的中位毫秒，不能相加。冷页指清空细页，操作系统文件缓存仍可命中。最后三列是整帧 P95 / P99 毫秒。

| 后端与反馈 | FPS | CPU | GPU | 呈现 | 冷页 | 转向 | 瞬移 |
|---|---:|---:|---:|---:|---:|---:|---:|
| OpenGL 默认 | 1081.31 | .6913 | .7120 | .1284 | 1.468 / 1.903 | 1.696 / 2.440 | 1.345 / 1.623 |
| OpenGL 稀疏 | 1125.70 | .7457 | .6071 | .0323 | 1.526 / 1.913 | 1.350 / 1.750 | 1.298 / 1.617 |
| Vulkan 普通 | 1550.14 | .3744 | .4498 | .0968 | 1.016 / 1.280 | .912 / 1.246 | 1.052 / 1.468 |
| Vulkan 默认 | 903.89 | .7086 | .6751 | .1100 | 1.646 / 2.109 | 1.713 / 2.020 | 1.348 / 1.672 |
| Vulkan 稀疏 | 888.62 | .7004 | .5636 | .1069 | 1.819 / 2.260 | 1.709 / 2.046 | 1.432 / 1.763 |

稀疏反馈改善了 GPU 时间，未稳定改善整帧。与默认 VT 的末帧最大差值为 OpenGL 2、Vulkan 1。默认 VT 与普通材质之间仍有局部差异，平均通道差 0.146 / 0.095，最大 254 / 114。

TestScene6 对照冻结基线，关闭 VT。各次 1600 帧预热、2600 帧采样，合并所有采样帧后取总帧数除以总时长。OpenGL 三对 709.73 → 714.13 FPS，截图一致。Vulkan 六对 699.18 → 707.19 FPS。两个版本都出现两档速度，单次差异可超过 10 FPS，截图最大通道差 3。另测 Forward Vulkan 完整复用，942.03 → 945.41 FPS，截图一致，两个版本均为 retainedHits 130868、sequenceHits 24928、sequenceCaptures 4。未改队列创建或绘制复用。

17 项 VT 与 44 项 FrameGraph 单测通过。本机证据目录 `build/vtdiag` 的 end、half、test、direct、large、editable、batches 系列。仍需在完整 SDK、多 GPU、实际大世界和系统冷缓存下验证。切换长帧、局部过滤差异也仍需跟踪。

## 第一轮进度（历史记录）

| 阶段 | 已实现和实测范围 | 边界 |
| --- | --- | --- |
| P0 | 冻结原版，检查旧工程并迁移 moss 的 64 像素 ABGR 页。OpenGL、Vulkan 支持同格式、整页、块对齐的 BC 局部上传。验证异步缓冲回读 | 使用现有 `Renderer.modifyTexture` 和 `requestBufferReadback`。VulkanDrv 只扩展局部上传并改注释，未改完整 Draw 记录复用、常规绘制、缓存和呈现 |
| P1 | 新增可选模块 `jme3-virtual-texturing`。PageSource、页表、按格式与色彩空间共享的页池、驻留、锁页、LRU 和上传预算 | 每个会话服务一个视口和自己管理的场景。物理页池总预算上限 256 MiB，另有页表、反馈、暂存、原材质等开销 |
| P2 | 固定偏移 `.dds.vt` 和 `.j3o.vt`，逐页 CRC，两个读盘线程，最多三批异步反馈。相同尺寸和采样规则的图层可共用反馈和 mip 回退。StreamedModel 支持先解析映射、按需加载 | 128×128 内区，每边 4 像素边界，BC 页保留压缩块。需 2 的幂次尺寸，可为矩形。只支持本地文件，不直接在压缩 JAR 内随机访问 |
| P3 | CPU 按页处理请求，或通过 Compute 将 32 个标记压缩到 1 个字。轮换反馈位置减少原子冲突。两种路径都测过 | 缺页轮换 4 相，命中轮换 8 相，导数与着色始终按完整分辨率计算。极细物体可能隔几帧才发出请求 |
| P4 | Unshaded、Lighting、PBRLighting、Terrain 在原材质中声明 VT 宏。Forward、Deferred、TiledDeferredCPU、TiledDeferredGPU 及 GPU Scene 均有运行记录。支持普通绑定、普通 Bindless 和 VT 传统绑定切换。SDK 批量生成、独立预览、Lightmap 及捕获锁页 | 关闭 VT 时走普通采样分支。帧图的已有 PreFrame 阶段先上传再发布，后处理阶段增加 VT/Compact、VT/Readback。物理池和页表由会话跨帧持有，未给常规桶插入额外 VT 资源声明 |
| P5 | RuntimePages 在 GPU 绘制页面，Compute 编码不透明 BC1，可按 UV 区域和边界失效 | 编码块经异步暂存读回再上传，未做 GPU 直接拷贝。默认地表绘制器适合独立不透明场景，其他输出可写 Painter |
| P6 | 稀疏两级目录，按驻留区域分配和回收 256 项叶行。TerrainQuad 使用共享地表来源，支持 16K 示例和局部刷新 | 虚拟分辨率在注册时确定。`trackTerrain` 按相机位置细分和合并四叉树优先区域，使用固定虚拟地址。反馈容量仍随逻辑页数增长 |
| P7 | 同一个 RuntimePages 在指定 mip 边界切换磁盘粗页和运行时细页。两后端都实测了混合模式和动态失效 | 需同布局、颜色编码及绘制内容匹配的 BC1 粗层。实时编辑只刷新动态层，离线粗层要另行重建 |

### 第一轮结束时的未完成项（历史）

以下仅为第一轮记录，第二轮和第三轮已补齐其中多项。当前状态见文首。

P0～P3 的基础目标已验证。P4～P7 都有可运行路径，仍需区分以下工作。

- 未实现的集成包括编辑器主 3DViewer 的 VT 模式、逐个绘制阶段声明的物理页池和页表依赖、自动分区烘焙，以及与表面卡片共享全局显存预算。现有 SDK 入口在 Asset Browser 的独立预览。
- 已有实现的局限包括 RVT 仅编码不透明 BC1 并通过异步暂存传输、地形虚拟地址范围固定、混合模式的磁盘粗页需离线更新。VT 与 Bindless 同时启用属于后续扩展。
- 待验收项包括真实 SDK 菜单与项目切换、操作系统文件缓存冷启动、多种 GPU 和实际大世界。仍需跟踪多材质局部高差异、首次编译和显式模式切换长帧。

## 使用

默认不创建会话。已有应用不需要添加依赖或更改代码。按需加入 `org.jmonkeyengine:jme3-virtual-texturing`，版本与引擎一致。使用桌面 OpenGL 4.3 或 Vulkan、SSBO、异步缓冲传输以及对应纹理格式。RVT 需要 Compute 和 BC1。内置材质在原始 .j3md 的 Defines 中声明 VT_ENABLED 与各纹理槽位宏，运行时由 VT 会话绑定。

1. SDK 使用配套本地引擎。原始 PNG/JPG 先按现有流程生成带 mip 的 DDS。Asset Browser 单选或多选 DDS、已转码源图、J3O，右键 **Build virtual textures**。同一个 DDS 只需转换一次。旧包会验证后复用或原子替换。模型 Preview 的 **VT** 按钮控制私有预览，悬停查看统计。不会改写原图、J3M 或 J3O。
2. 初次加载希望省去完整 DDS 解码时，使用 `StreamedModel.load`。它使用独立标准 DesktopAssetManager。映射校验会在加载期间读取源图和生成物的 SHA-256。已生成映射时这部分磁盘读取仍有成本。嵌入式纹理、裁剪遮罩、不支持的材质槽走普通加载。完整纹理首次恢复后会保留。
3. 已加载模型、SDK 私有副本或自定义加载器可用 `VirtualTextures.discover`。该路径保留完整普通材质。粗页未齐时继续普通绘制。可在加载期间调用 `warmFallback(8)` 预热可见物体的普通管线。默认 0，不保证预热未出现的变体。
4. 只在渲染线程的帧边界挂接、切换、关闭。在后台读取独立场景和生成页包。不要让不同视口同时修改同一几何体。保存或普通烘焙前先恢复普通材质。

```java
// 第一步：在加载阶段准备模型。设备能力从渲染线程复制。
var caps = Set.copyOf(renderer.getCaps());
var model = StreamedModel.load(assets, "Models/House.j3o", caps, 32, 16, true);
// 第二步：回到渲染线程挂载。
rootNode.attachChild(model.scene());
model.attach(viewPort);
// 第三步：待视口初始化后，请求切回普通模式，下一帧继续运行，不阻塞读盘。
model.prepareOrdinary(ioExecutor).thenAccept(swap -> app.enqueue(() -> swap.run()));
// 第四步：交换完成后才可保存、烘焙。后续帧可重新启用。
model.resume();
// 第五步：退出场景时直接释放，不要求先恢复整图。
model.scene().removeFromParent();
model.close();
```

```java
// 第一步：对已加载的独立场景解析页包。
var vt = new VirtualTextures(assetManager, 16, 8, true);
vt.discover(scene, new TextureCatalog(assets));
vt.warmFallback(8);
vt.attach(viewPort);
// 第二步：在后续帧切回原始材质。暂停保留页池，视口不再执行 VT 工作。
vt.park();
// 第三步：恢复与彻底关闭分别在需要时调用。
vt.resume();
vt.close();
```

多层材质按适用的主 UV 创建最多三层的 Stack。保留遮罩原纹理的 Alpha 供深度、运动矢量和阴影使用，跳过带打包视差的法线。Lightmap 沿用原 UV2、覆盖率和有效性门控，只向已有 mip 请求，缺失时可回退原图。当前仍保留普通 Lightmap，不能据此推算整座场景的显存节省。

页包 v2 把 DDS 中最后一个常规页之后的 BC mip（最长边 64 到 1 像素）合并到一张常驻页，每级各自保留边界。原 v1 页包仍能读取，再次执行 **Build virtual textures** 会自动升级。地形四叉树从原来的常规粗页开始。旧引擎无法使用新页包，跨机器时请配套更新。VT 光照着色器在未启用裁剪和遮罩的变体上提前做深度测试，减少被遮挡像素的反馈。常驻尾页不写反馈。

普通烘焙优先暂停 VT。大场景也可在初始化后用 `vt.prefetch(geometry, mip, u0, v0, u1, v1)` 获取区域。每帧检查 `region.isReady()`，准备好后在一次 `region.capture(...)` 内同步绘制六面，完成或取消都要 `region.close()`。超过页池容量会拒绝整次锁定。调用方负责分区和处理超时。多层纹理 v2 实测锁定 87 页并释放。`TestVirtualTextures` 打开 `verifyCapture` 后，单张 4K 贴图在锁定区域内连续烘焙两次 128×128 RGBA16F 六面贴图。两次逐面校验值相同，六面均非纯色，OpenGL 和 Vulkan 结果也一致。实际大世界分区烘焙和与表面卡片共用显存预算仍需场景级验证。

## Windows P0 验收

环境为 Windows、RTX 5080、驱动 621.01、JDK 25。下表均为 1600×900 窗口。CPU 提交、GPU 渲染与呈现可重叠，不能简单相加。OpenGL 呈现记录窗口 swap 调用，Vulkan 在测试目录内编译 VulkanSwapchain 的临时副本，记录 vkQueuePresentKHR 调用。耗时含 API 等待，不代表屏幕扫描输出时刻。出货代码没有这些计时代码。

### 原版与 VT 关闭

TestScene6，TiledDeferredGPU，GPU Scene，预热 1600 帧，每轮 2600 帧。第二轮先跑关闭版。两版各自按三轮吞吐量取中位。CPU、GPU、呈现列为各轮中位耗时再取中位，单位 ms。

| 后端 | 模式 | 三轮 FPS | 中位 FPS | CPU | GPU | 呈现 |
| --- | --- | --- | ---: | ---: | ---: | ---: |
| OpenGL | 原版 | 723.710 / 710.181 / 723.251 | 723.251 | 1.2860 | 1.3088 | 0.0321 |
| OpenGL | 关闭 | 712.119 / 724.312 / 722.138 | 722.138 | 1.2873 | 1.3098 | 0.0320 |
| Vulkan | 原版 | 725.299 / 697.357 / 696.995 | 697.357 | 1.2063 | 1.3620 | 0.0998 |
| Vulkan | 关闭 | 698.830 / 696.594 / 730.690 | 698.830 | 1.2069 | 1.3613 | 0.0981 |

- OpenGL 中位差 −1.113 FPS，六张原始 RGBA 完全相同。Vulkan 中位差 +1.473 FPS，第二轮完全相同，六张对照共同参考帧最大差 1/255。单轮存在超过 10 FPS 的偏差，OpenGL 两版本各有一次 60 ms 以上的长帧。这个结论只适用于多轮中位数。
- Vulkan 另测 Forward，关闭 GPU Scene，启用 retainedGeometry、retainedMaterialDraws 与 preparedDrawDiagnostics。预热 2200 帧，采样 4000 帧，940.897 → 942.552 和 933.878 → 928.869 FPS。四次都是 sequenceHits 24928、sequenceCaptures 4、retainedHits 130868。第一组原始图最大差 3/255，一张原版与另一轮关闭版哈希相同。
- TestScene6 引用模型已变化，原版和关闭版均有 103 条 Linked Lightmap skipped。不能用它验收真实 Lightmap。独立测试另用 TestGame 的 2048×4096 RGBA16F 副本、UV2 和静态接收物体，OpenGL TiledDeferredCPU 与 Vulkan Deferred 均命中 1 个接收者，读页错误为 0，对各自普通版最终图最大差 1/255。

### 开启 VT

Sponza.gltf 副本，69 张 DDS 生成 69 个页包，103 个网格，24 个 Stack，GPU Scene 25 批，TiledDeferredGPU。用原图键解析注册表。相机从大厅内出发，两盏固定方向光，不启用阴影。使用 32×32 页池、每帧最多上传 16 页、Compute 反馈和三线性过滤。两种色彩空间的物理池合计 37,879,808 字节。

预热 600 帧，采样 2400 帧。清空细页后静止 800 帧，快速转向 800 帧，按 9 帧间隔瞬移 735 帧，末尾 65 帧回到固定位置。冷缓存只指 VT 细页，不清空操作系统文件缓存。以下 CPU、GPU、呈现为中位 ms，各动作列为整帧 P95 / P99 ms。最后一列为整个采样段的最长帧。

| 后端 | 模式 | FPS | CPU | GPU | 呈现 | 冷页 | 转向 | 瞬移 | 最大 ms |
| --- | --- | ---: | ---: | ---: | ---: | --- | --- | --- | ---: |
| OpenGL | 普通 | 1888.54 | .448 | .443 | .029 | .812 / 1.115 | .727 / .915 | .770 / .978 | 1.49 |
| OpenGL | VT | 1112.66 | .772 | .786 | .032 | 1.494 / 2.018 | 1.411 / 1.875 | 1.251 / 1.652 | 5.46 |
| Vulkan | 普通 | 1664.01 | .354 | .449 | .090 | .934 / 1.197 | .797 / 1.033 | .861 / 1.090 | 4.78 |
| Vulkan | VT | 1004.79 | .599 | .648 | .099 | 1.686 / 2.158 | 1.404 / 1.765 | 1.324 / 1.913 | 6.52 |

- 开启后有明显成本。相对普通绑定，GPU 中位增加约 0.34 / 0.20 ms。最终画面 RGBA 各字节平均绝对误差为 0.146 / 0.095，最大差 254 / 114，差值大于 5 的通道占 0.256% / 0.042%。三线性过滤前均值为 0.762 / 0.728，启用三线性但未打包 mip 尾部时为 0.464 / 0.427。仍需排查局部高差异、各向异性和裁剪边界，不能承诺开启后逐像素一致。
- v2 首轮 GPU 中位 1.378 / 1.109 ms。改成直接计算 mip 起点后为 1.343 / 1.094 ms。独立枚举验证 361 种 2 的幂次宽高组合与逐级累加的偏移一致。上表为继续优化深度测试和尾页反馈后的结果。
- 32×32 测试累计上传 276,071,296 / 79,384,832 字节，含预热。请求计数中的未驻留比例 8.58% / 2.39%，包含等待中的重复请求。扩大页池会增加显存。没有跨项目的固定最优预算。
- 以下是升级页包前的单项性能对照。单张 4K BC3、Forward、16×16 页池和每帧 8 页。普通版与 SVT 最终像素最大差 1/255。压缩反馈降低回读字节数，小场景的 CPU 反馈仍具竞争力。

| 后端 | 方式 | CPU | GPU | 呈现 | 冷页 | 转向 | 瞬移 |
| --- | --- | ---: | ---: | ---: | --- | --- | --- |
| OpenGL | SVT CPU | .202 | .120 | .129 | .622 / 1.020 | .673 / .877 | .504 / .602 |
| OpenGL | SVT Compute | .232 | .111 | .123 | .830 / 1.168 | .649 / .821 | .470 / .622 |
| Vulkan | SVT CPU | .351 | .091 | .091 | .998 / 1.469 | 1.071 / 1.375 | .732 / .970 |
| Vulkan | SVT Compute | .357 | .097 | .093 | 1.008 / 1.509 | 1.020 / 1.308 | .768 / 1.007 |
| OpenGL | RVT | .387 | .098 | .029 | .846 / 1.339 | .990 / 1.358 | .624 / .774 |
| Vulkan | RVT | .380 | .104 | .092 | 1.210 / 1.754 | 1.626 / 2.052 | .969 / 1.271 |
| OpenGL | 混合 | .362 | .095 | .029 | .759 / 1.051 | .845 / 1.212 | .677 / .877 |
| Vulkan | 混合 | .385 | .102 | .094 | 1.251 / 2.031 | 1.572 / 1.902 | .924 / 1.339 |

- 开启普通 Bindless 偏好后，切换三张 4K PBR 纹理。全局改变策略曾导致 Vulkan 超过 1 秒的管线重建，最终改成仅约束 VT 材质及其 GPU Scene 副本。v2 页包复测包含透明裁剪、锁页和释放。Vulkan 四次切换为 6.09 / 4.86 / 13.18 / 4.51 ms，最后彻底恢复为 6.99 ms。OpenGL 为 32.36 / 5.97 / 3.12 / 3.64 ms，最后彻底恢复为 27.40 ms。切换仍可能有长帧，应在加载阶段预热。早期首次未预热测试还出现过 64.56 / 667.79 ms，不计入移动数据。
- `TestStreamedModel` 两后端都延迟了 66 个纹理实例，准备普通模式后归零，再次启用通过。真实地形示例中，相机近移、瞬移和区域刷新后，OpenGL 16K 实时地形写入 239 页，Vulkan 混合地形写入 210 页（v2），均无读页失败。Vulkan 退出时存在 ReflectionAllocator 的零容量直接缓冲释放警告，原版也会出现，尚未定位。

## 复现步骤

使用独立可写的资产副本，保留项目相对路径与 `.jme-textures.properties`。准备匹配引擎的本机 DLL 目录。运行以下命令前，设置 `$natives`、`$dds`、`$assetsCopy`。基准要求每次输出目录均不存在。脚本固定 1600×900 窗口，未开启独占全屏或离屏应用。

```powershell
.\gradlew.bat -I tools/vt/benchmark.gradle :jme3-virtual-texturing:test :jme3-examples:vtBenchmarkClasspath
py -3 tools/vt/measure.py opengl $dds $natives --mode cpu --out build/check-gl-cpu
py -3 tools/vt/measure.py vulkan $dds $natives --mode compute --out build/check-vk
py -3 tools/vt/measure.py opengl $assetsCopy $natives --scene Models/Sponza/Sponza.gltf --prepare-packs --path TiledDeferredGPU --pool-side 32 --uploads 16 --out build/check-scene
py -3 tools/vt/measure.py vulkan $assetsCopy $natives --scene Models/Sponza/Sponza.gltf --path TiledDeferredGPU --pool-side 32 --uploads 16 --out build/check-scene-vk
```

- `--mode off` 测普通纹理，`--first-use` 把首次启用计入采样。默认 Compute 路径在预热阶段已开启，测量开始时调用 `clearFinePages()`。
- `--model PBRLighting --stack --mask --cycle --restore --bindless` 需要同目录的 `normal.dds` 与 `orm.dds`。会测试区域锁定、普通模式的 Bindless 偏好、帧边界切换和对象身份恢复。
- `--model PBRLighting --lightmap <副本路径>` 要求 ProbeLightmapAsset 副本在 DDS 的父目录树内。`--runtime` 生成地表页，`--coarse <BC1文件>` 测试混合来源。
- 可运行示例位于 `jme3test.texture` 包。TestVirtualTextures 的 V 暂停或恢复，B 在普通模式切换 GPU Scene 的 Bindless 偏好。TestVirtualTerrain 演示实时与混合页。TestStreamedModel 演示加载前解析与异步恢复。各入口的类注释给出了参数。
- 本机临时证据保存在 `build/vtdiag/`。前缀 `scene`、`scene2`、`scene3` 为原版与关闭，`base-retained*`、`off-retained*` 为完整序列复用检查，`lit-off-*` 和 `early-*` 为多材质对照。`linear-*`、`tail-*`、`offset-*` 分别为三线性、加入 mip 尾部、直接计算偏移的中间版本。`final-*` 为旧包单项验收，`checked-*` 为新包切换和 Lightmap 复测。基准输出原始 CSV、RGBA、PNG 和日志。这些目录不随代码迁移。
- 模块单测 12 项通过。含 J3O 原图键与 DDS 键双引用、延迟加载与恢复、矩形 mip、旧包与 CRC、尾部寻址和边界、共享预算与锁页、稀疏目录、四叉树瞬移等。SDK 仅做独立 javac 与 AssetVirtualTextureSmoke 的 OpenGL/AWT 图像测试，63,504 个非背景像素，平均通道差约 0.035。未构建或启动完整 SDK，尚需真实 IDE 菜单、多选、预览及切换项目的交互验收。
