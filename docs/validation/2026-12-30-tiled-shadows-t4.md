# TileBasedShadows T4 验收记录

2026-12-29 至 30，Windows，RTX 5080，驱动 621.01。引擎分支 `dev_feature_lightmap_baker`。优化前为 `cd7897968a8e`，已经支持六面分块阴影。新版 T4 使用同一基线加本次阴影改动。兼容的 SDK 参考版本为 `19b3cd130b8a`。本轮没有构建和启动 SDK。

[交互报告](../../build/tbs-cd78-tetra/report/index.html) · [逐帧](../../build/tbs-cd78-tetra/report/frames.csv) · [每组汇总](../../build/tbs-cd78-tetra/report/pairs.csv) · [计时](../../build/tbs-cd78-tetra/report/timing.csv) · [Draw](../../build/tbs-cd78-tetra/report/draw.csv) · [类和着色器来源](../../build/tbs-cd78-tetra/report/sources.json) · [检查记录](../../build/tbs-cd78-tetra/report/checks.txt)

这些链接指向本机本批次的 build 目录。执行 clean 或转移机器前保留整个 `build/tbs-cd78-tetra` 目录。离屏与窗口计时使用 JDK 25 增量编译的引擎工件，复用相同的未改类。Java 11 工程另行编译并通过 61 个单测。工作树 ShadowManager 用显式类型转换替代实验工件中的模式变量。两份采样着色器的六面分支在采集后仅调整缩进，已逐行去掉行首空白进行比对。最终 Gradle 工件单独跑切换测试。

本批共 500 个有效采集进程，包括 208 次离屏主测、144 次原生窗口测试及各项复核。371 组对照，共 10,058 对同位置采样。48 组关对关里 33 组没有超差，全部累计为 31,545 / 696,729,600，约 0.00453%。聚合比例容易掩盖单帧峰值。部分进程有 ReflectionAllocator 的 DirectByteBuffer 销毁警告，日志保留，未验证其内存影响。

从本地文件打开报告，已检查 8 个页签、371 组对照、2,068 个链接和三种窗口宽度。拖动时切换对照可保留光源旋转 #8 与 26% 分界位置。[浏览器记录](../../build/tbs-cd78-tetra/html-final.log) · [最终构建](../../build/tbs-cd78-tetra/final-gradle.log) · [OpenGL 切换](../../build/tbs-cd78-tetra/release-G/run.log) · [Vulkan 切换](../../build/tbs-cd78-tetra/release-V/run.log)

## 如何复现与恢复

在渲染线程的两帧之间设置视口阴影管理器。项目默认保持关闭。运行 `jme3test.light.TestTiledShadows`，T 切换分块，P 切换投影与深度组合，M 显示图集，R 恢复项目设置。离屏验证用 `--verify` 和 `--verify --vulkan`。两个后端的 Forward、Deferred、TiledDeferredCPU、TiledDeferredGPU 均在第 9 阶段恢复，采集比较 0 个像素变化。该项为同一进程切换验证。

```java
// 第一步：在现有视口开启分块，点光优先用四面体与 16 位深度。
ShadowManager shadows = renderManager.getShadowManager(viewPort);
shadows.setTileBasedShadowsEnabled(true);
shadows.setTiledShadowQuality(true, true);

// 第二步：保留分块，单独比较六面及浮点深度。动态分辨率和新剔除仍可生效。
shadows.setTiledShadowQuality(false, false);

// 第三步：先将投影光源数恢复到传统路径的 64 盏以内，再关闭。
shadows.setTileBasedShadowsEnabled(false);
```

TestGame 的 `assets/Scenes/TestShadow.j3o` 与 `PointShadow240.j3o` 为本次新建。后者有 240 个运动点光，文件默认 60 盏投影。全投影测试在开启分块后，对根节点本地光列表中每个 PointLight 调用 `setCastShadow(true)`。读盘脚本校验文件散列、数量与运动灯位。对象和材质没有替换为另一个测试场景。

## 画面与帧率

每个进程独占本套测试的 GPU 锁。主测 208 次。VD、VF、GD、GF 分别为 Vulkan 延迟 GPU、Vulkan 前向、OpenGL 延迟 GPU、OpenGL 前向。进程编号为下表前缀加 `-Boff`、`-Noff`、`-Bon`、`-Non`，分别代表原关、新关、原开、新开。预热后依次静止 48 帧、移动 48 帧、旋转光源 48 帧。静止取 0 和 47，其余各取 0 至 44 每 4 帧和 47。相同位置配对，每帧 960 × 540。任一 RGB8 通道绝对差大于 2 计一次超差，完整序列分母为 14,515,200 个像素位置。表中各个对照列给出整段累计数。

计时在截图之后独立进行。三轮静止、移动、旋转，每阶段 144 帧，灯阵和原生窗口为 80 帧。前 30 帧不计，用相邻更新入口间隔均值的倒数计算每轮 FPS，再取中位数。主表列静止机位 FPS。程序灯阵与读盘的运动灯即使相机静止仍会移动。前四个场景仅方向光投影，用于检验旁路。全投影 240 超过普通路径上限，仅比较两版开启。

| 场景 | 进程前缀 | 预热 | 原关 | 新关 | 原开 | 新开 | 关对关 | 开对开 | 原关对新开 |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| TestSDFGI | A-VD-0 | 700 | 627.2 | 755.8 | 670.8 | 466.7 | 0 | 22,677 | 0 |
| TestSDFGI2 | A-VD-1 | 700 | 383.8 | 342.1 | 359.5 | 398.9 | 48 | 22 | 22 |
| TestScene5 飞船 | A-VD-2 | 520 | 223.4 | 242.0 | 175.1 | 242.8 | 2,082 | 3,198 | 860 |
| JungleFoliage | A-VD-3 | 500 | 140.8 | 186.9 | 192.0 | 185.6 | 41 | 6,100 | 6,121 |
| CSM + 点光 + 聚光 | A-VD-4 | 240 | 740.0 | 1,140.2 | 1,125.2 | 1,072.9 | 0 | 292,478 | 292,479 |
| CSM + 局部 + 烘焙 | A-VD-5 | 240 | 1,141.8 | 1,174.3 | 1,362.9 | 1,252.9 | 1 | 291,610 | 291,613 |
| 点光 | A-VD-7 | 240 | 889.6 | 1,303.1 | 1,642.0 | 1,876.2 | 0 | 290,490 | 290,489 |
| 聚光 | A-VD-8 | 240 | 1,572.9 | 1,473.8 | 1,961.7 | 1,821.3 | 0 | 30 | 30 |
| Alpha Test | A-VD-10 | 200 | 1,497.3 | 1,441.0 | 1,512.6 | 1,441.4 | 0 | 50 | 50 |
| TestShadow | J-VD-12 | 240 | 1,455.9 | 1,394.9 | 1,225.1 | 1,697.7 | 0 | 235,297 | 235,297 |
| PointShadow240 · 60 投影 | J-VD-13 | 120 | 19.8 | 19.2 | 262.8 | 793.9 | 0 | 19,141 | 19,141 |
| PointShadow240 · 240 投影 | J-VD-14 | 120 | — | — | 37.3 | 246.1 | — | 115,629 | — |

## 240 盏全投影

预热 120 帧。每行左右分别为 `J-路径-14-Bon` 与 `J-路径-14-Non`。CPU 与 GPU 是同一进程计时后静止剖析的阴影部分，单位 ms。剖析的 CPU 含准备、提交及等待。呈现使用 `wi-路径-14-Bon` 和 `wi-路径-14-Non`，列出静止机位原生 present 的 P50 毫秒，包含等待 GPU 的时间，不与 GPU 相加。没有测显示器扫描与 HDR 共享纹理链路。

| 路径 | 静止原开 → 新开 FPS | 移动 | 旋转 | CPU 阴影 | GPU 阴影 | 窗口 FPS | 呈现 P50 | 超差 | 占比 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| VD | 37.3 → 246.1 | 37.5 → 241.3 | 38.9 → 241.8 | 1.308 → 0.366 | 26.158 → 3.523 | 37.2 → 244.0 | 24.187 → 2.623 | 115,629 | 0.79661% |
| VF | 37.4 → 235.5 | 37.4 → 235.4 | 38.8 → 234.4 | 1.377 → 0.472 | 26.107 → 3.470 | 36.9 → 231.8 | 24.148 → 2.497 | 94,075 | 0.64811% |
| GD | 63.7 → 176.0 | 57.3 → 174.8 | 61.3 → 168.1 | 14.608 → 0.417 | 13.059 → 3.550 | 68.2 → 238.9 | 0.084 → 0.066 | 116,187 | 0.80045% |
| GF | 70.9 → 210.2 | 74.6 → 210.4 | 75.6 → 208.4 | 12.312 → 0.321 | 10.749 → 3.633 | 61.9 → 230.2 | 0.084 → 3.004 | 94,063 | 0.64803% |

图集从 4864 × 4864 Depth32F 变为 2048 × 1920 Depth16。点光四面共享一块方形区域，像素密度、滤波范围与精度随之变化。OpenGL 原版未走跨光源 MDI。不能将帧率提升归于单项改动。[Vulkan 延迟峰值左图](../../build/tbs-cd78-tetra/report/frames/J-VD-14-Bon/1-32.png) · [右图](../../build/tbs-cd78-tetra/report/frames/J-VD-14-Non/1-32.png) · [绝对差 ×16](../../build/tbs-cd78-tetra/report/diff/J-VD-14-Bon_J-VD-14-Non/1-32.png)。TestShadow 主要为地面及投影轮廓变化，灯阵还有少量明显的局部亮度变化。

## 尚未解决或不能外推的结果

- Vulkan 前向 TestSDFGI，`A-VF-0` 和 `R-VF-0` 的关对关在旋转 #16 均有 22,382 个超差。原版关对原版开出现相同峰值。独立旋转 `Y-VF-0` 关对关全段仅 4 个。仍需定位。Vulkan 延迟 `A-VD-0` 开对开 22,677，原版开启自比 22,697。
- Vulkan 延迟 Jungle，`A-VD-3` 开对开 6,100，`R-VD-3` 同条件复核 60，新版开启首测与重跑 6,123。未证明存在固定偏差，也不能排除闪烁。报告按相邻采样间有符号差的变化大于 2 统计时序残差，无法覆盖未采样帧。
- OpenGL 前向混合光开对开静止 FPS 从 `A-GF-4-Bon` 1,522 到 `Z-GF-4-Non` 462，复测 `R-GF-4` 从 1,572 到 1,365。波动较大。原始 `A-GF-4-Non`、`A-GF-5-Non` 使用修订前的三角形保护区，另存未参与正式配对。`A-GF-9-Boff` 初始化没有完成，单独补采为 `B-GF-9-Boff`。
- 仅部分场景与路径有独立阶段或同版本复核。以交互报告实际列出的组合为准。未在其他显卡上验证深度格式支持。未修改 VulkanDrv、RayFlux、主视口剔除、完整绘制缓存与 SDK。

## 完整 Draw 检查

`di2-VD-4` 为 Vulkan 延迟混合光，预热 240 帧后移动 48 帧，累计值包含预热。开启 preparedDrawDiagnostics、preparedDraws 和 retainedGeometry，保持 preparedReadOnlyBuffers 默认关闭。计数来自整个视口。

| 进程 | preparedDrawHits | preparedDrawMisses | submissionBuilds | retainedHits | materialHits | sequenceHits | sequenceCaptures |
|---|---:|---:|---:|---:|---:|---:|---:|
| [di2-VD-4-Boff](../../build/tbs-cd78-tetra/di2-VD-4-Boff/run.log) | 3390 | 354 | 13 | 0 | 0 | 0 | 1 |
| [di2-VD-4-Noff](../../build/tbs-cd78-tetra/di2-VD-4-Noff/run.log) | 3379 | 365 | 13 | 0 | 0 | 0 | 1 |
| [di2-VD-4-Bon](../../build/tbs-cd78-tetra/di2-VD-4-Bon/run.log) | 1657 | 359 | 7 | 0 | 0 | 0 | 0 |
| [di2-VD-4-Non](../../build/tbs-cd78-tetra/di2-VD-4-Non/run.log) | 1658 | 358 | 7 | 0 | 0 | 0 | 0 |

固定 UI 对照 `di3` 的八个进程 retainedHits 均为 1,148。另跑 TestRGIRetainedLighting，原版、新版及各自复测的 materialHits 均为 114，sequenceHits 和 sequenceCaptures 均为 144。同后端每次对比原版 144 张图逐字节一致。跨后端严格断言失败，六个进程均在 Lighting 第 9、24 帧各有一个字节相差 1，关闭复用后也复现。[逐帧校验](../../build/tbs-cd78-tetra/report/retained.csv)。这些测试验证了已命中的复用路径，不能证明带 SSBO 的分块深度包本身享受完整 Draw 复用。


## Windows P0 窗口呈现

空场景 1600 × 900，其他场景 960 × 540。VSync 关闭。每列为三轮的静止机位 FPS 中位数和原生呈现 P50 毫秒。后缀与离屏表相同。每个进程单独启动，日志中的 INTERVAL 为应用帧间隔，PRESENT 为实际呈现回调间隔。SAMPLE 仅计一次 update 内部的工作。离屏与窗口的结果不能相互替代。其他路径及动态阶段见交互报告的 Windows 呈现页。

| 窗口进程前缀 | 场景 | 原关 FPS，ms | 新关 FPS，ms | 原开 FPS，ms | 新开 FPS，ms |
|---|---|---:|---:|---:|---:|
| wi-VD-11 | 空场景 | 1,068.6，0.480 | 798.2，0.690 | — | — |
| wi-VD-0 | TestSDFGI | 529.9，0.355 | 479.0，0.381 | 518.3，0.361 | 510.3，0.367 |
| wi-VD-1 | TestSDFGI2 | 370.0，0.646 | 374.4，0.689 | 383.4，0.667 | 364.2，0.670 |
| wi-VD-2 | 飞船 | 240.7，0.339 | 239.9，0.343 | 241.3，0.342 | 244.4，0.337 |
| wi-VD-3 | Jungle | 202.8，0.315 | 197.9，0.334 | 205.0，0.325 | 202.2，0.328 |
| wi-VD-4 | 混合光 | 602.7，0.424 | 644.4，0.400 | 785.6，0.368 | 719.6，0.398 |
| wi-VD-5 | 烘焙与混合光 | 745.5，0.401 | 735.6，0.381 | 621.0，0.426 | 723.7，0.411 |
| wi-VD-12 | TestShadow | 757.2，0.399 | 712.0，0.397 | 698.1，0.443 | 691.0，0.450 |
| wi-VD-13 | PointShadow240 · 60 投影 | 20.5，0.378 | 19.9，0.384 | 259.6，2.176 | 526.8，0.395 |
| wi-VD-14 | PointShadow240 · 240 投影 | — | — | 37.2，24.187 | 244.0，2.623 |
