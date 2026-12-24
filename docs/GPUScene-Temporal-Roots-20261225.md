# 飞船预览的 GPUScene 与 TAA

引擎工作区基于 `baa516e67`，配套 SDK 工作区基于 `94dd6cccc`。本轮只改引擎 GPUScene 的历史数据处理和测试。SDK、VulkanDrv、RayFlux、场景资源及后处理设置保持不变。

## 为什么 SDK 预览会多一层

SDK 的 `PreviewDebugProcessor.initialize` 把调试节点作为另一个根挂在视口上。启用自动 GPUScene 后，`ViewportPipelines` 为视口里的每个根建立一层处理管线。飞船和调试节点在场景中并列，两层管线最后共用一个 TiledDeferredGPU。测试中外层调试根登记 0 个实例，内层飞船登记 683 个。

旧版 TAA 只查最外层。两层各自扫描整个视口时，飞船的网格被当作需要 CPU 保留上一帧顶点的对象。内层登记 GPU 绘制数据时又释放这些 CPU 快照。新实现先让各层登记自己的绘制数据，最后一个活动层只执行一次视口采集。采集时检查各活动层，已由 GPUScene 管理的网格沿用 GPU 历史。普通网格仍由原路径处理。

## 对照条件

- 仅运行独立 Vulkan 离屏诊断，单进程串行，关闭垂直同步和限帧。用同一个 `TestScene5.j3o`，以空调试根模拟 SDK 的第二个根。未启动或构建 SDK。
- 以 `WorldSettings.createPostProcessor` 加载后处理。启用 TAA、屏幕空间阴影、SSGI 漫反射与反射、HorizonAO、自动曝光、Bloom 和调色。SSGI 半分辨率。RayFlux 全分辨率，关闭快速重建，手动步数，GPU 材质体素化与单色三角形。关闭 VT 预览。
- 机位 (5.5265, 3.4939, 3.2764)，视野 45°。预热 720 帧，静止和移动各计 400 帧。固定模拟步长，仅比较实际墙钟吞吐量。第 600、699、1140、1155、1180、1220、1650、1680 帧读取 RGB，均在计时区间外。分阶段统计另取第 1700 帧之后的样本。
- 首次诊断的 Java 进程大量记录了释放直接缓冲区失败的警告。排除该轮，后续所有对照的 JVM 都开放相同的直接缓冲区反射访问权限，确认无此警告。
- 此前显存分配测试也使用了飞船的 WorldSettings，但仅有一个场景根，关闭了 SSGI，开启 RayFlux 快速重建，机位也不同。其 2K 结果不能作为本测试的旧版基线。

## 整帧吞吐量

| 分辨率及顺序 | 静止 FPS 修改前 → 修改后 | 移动 FPS 修改前 → 修改后 |
|---|---:|---:|
| 1550×740 双根，先旧后新 | 115.74 → 291.56 | 116.61 → 294.69 |
| 1550×740 双根，先新后旧 | 117.83 → 280.33 | 129.64 → 321.84 |
| 1550×740 单根，先新后旧 | 289.71 → 279.45 | 306.56 → 310.48 |
| 2560×1440 双根，先旧后新 | 115.65 → 218.21 | 117.66 → 222.46 |

单根对照只测了一轮，静止下降约 3.5%，移动增加约 1.3%，没有足够证据判断单根模式存在稳定收益或退化。双根两轮的差异明显大于轮间波动。

## CPU 与 GPU

下表是两层 `GpuScene/CullAndCompact` 的时间之和。该 CPU 区间包含 TAA 历史采集和用于 GPU 剔除的命令准备。GPU 时间来自渲染器阶段计时。两者均只覆盖这一段。

| 双根节点 | CPU 毫秒 修改前 → 修改后 | GPU 毫秒 修改前 → 修改后 |
|---|---:|---:|
| 1550×740 先旧后新 | 4.527 → 0.182 | 0.030 → 0.031 |
| 1550×740 先新后旧 | 4.358 → 0.180 | 0.030 → 0.031 |
| 2560×1440 先旧后新 | 4.746 → 0.182 | 0.030 → 0.031 |

按 Windows P0 基线，分别观察 CPU 提交、GPU 渲染和窗口呈现。本轮提升主要来自 CPU 少做重复采集。离屏没有 SDK 的交互、窗口交换与桌面合成，实际 SDK 帧率仍须用户更新引擎并重新构建 SDK 后确认。

## 画面对照

[1550×740 对照](../build/rayflux_shader/terrainMotion/lodscale/MultiRootShip/GPUScene-Temporal-Roots.html)中，双根两轮和单根一轮共 24 对图，单个 RGB 通道最大差值为 1/255。修复版单根和首轮双根的 8 对图逐像素相同。[2560×1440 对照](../build/rayflux_shader/terrainMotion/lodscale/MultiRootShip2K/GPUScene-Temporal-Roots.html)中，8 对图单通道最大差值为 5/255，没有通道差值超过 10 的像素，未达到逐像素完全相同。滑块页面和原图保存在本机 build 目录，清理构建输出会移除它们。

## 引擎回归测试

```powershell
.\gradlew.bat --offline --no-daemon --max-workers=1 :jme3-core:test --tests 'com.jme3.renderer.gpuscene.*' --tests 'com.jme3.renderer.temporal.*' --tests 'com.jme3.renderer.framegraph.ViewPortFrameGraphTest'
```

44 项通过，含两项新增用例。分别验证隔着禁用层仍能识别有效 GPU 历史，以及最内层启停时普通透明物体仍只采集一次。
