# Jungle 的 RayFlux、地形速度与 TAA 回归

2026-12-23。引擎基线 `e77151425`，RayFlux `058eeda26`，地形与 TAA `aa24fee14`，SDK `54371b158`。本机互动报告位于 `build/rayflux_shader/incremental/` 下的 `RayFlux.html` 和 `Terrain-TAA.html`，包含原始日志链接与截图。构建目录中的文件不随 Git 同步。

测试机为 RTX 5080，Vulkan，TiledDeferredGPU。整帧时间包含渲染线程工作、命令提交和等待。GPU 时间单独取自 DetailedProfiler。离屏测试不包含 Windows 窗口呈现，不能直接与 SDK 或独立全屏的 FPS 比较。

## RayFlux 增量更新

在 SDK 的项目 Render 或场景 RayFlux 设置中，勾选 GPU near field、GPU material voxelization 和 One color per triangle 后，Incremental transform updates 生效。配置键 `sdfgi.incrementalTransforms` 缺省为 true。取消勾选可恢复旧路径。此选项保留原取色模式，不会自动把逐片元改成三角形单色。

旧路径已经支持级联滚动。问题出在地表草株换位时，近场候选集和几何快照一同失效。新路径复用驻留三角形数据，只提交变化实例的变换，更新旧位置和新位置的联合区域，并扩展距离传播范围、对齐可见性块。每个变换记录为 48 字节。在滚动和变换同帧时会完整刷新受影响的级联。成员、拓扑、材质、LOD、镜像或边界等变化不满足复用条件时仍可完整重建。CPU 和逐片元取色沿用旧路径。探针仍按预算更新。

本机 Godot 源码的 version.py 为 4.1.0 dev。gi.cpp 的 SDFGI 更新区域及 renderer_scene_cull.cpp 的静态 GI 筛选提供了参考。JME 仍保留变化的草参与 GI。Jungle 原包头为 4.3.0，不能把本机 4.1 开发版直接当作该 Demo 的实际引擎。

### 三场景修改前后

1386 × 614，固定模拟时间，两个进程预热后轮换先后顺序。每种机位取 6 轮，每轮 300 帧的 FPS 中位数。内存中统一使用 GPU 三角形单色，不改场景文件。RGB 为 8 位通道绝对差，均差和峰值取该组最差值。

| 场景 | 静止 FPS 前 → 后 | 移动 FPS 前 → 后 | 静止及移动图对 | 最大均差 | 峰值 |
|---|---:|---:|---:|---:|---:|
| TestSDFGI.j3o | 889.76 → 924.21 | 941.52 → 1010.90 | 2 + 5 | 0 | 0 |
| TestSDFGI2.j3o | 556.12 → 597.05 | 819.56 → 829.38 | 2 + 5 | 0 | 0 |
| TestScene5 飞船 | 234.27 → 237.09 | 227.04 → 229.52 | 2 + 5 | 0.010025 | 4 |

这三个场景未测到帧率回退。每帧时间差仅为 0.014 至 0.123 ms，不能将全部变化归为优化收益。另以保存的取色偏好关闭增量验证 21 对图，最大均差 0.009997，峰值 4。单个方块移动及返回的可见性、距离和表面颜色 9 对调试图逐像素相同，更新从 4,194,304 格和 770,408 B 降到 415 格和 48 B。

### Jungle 草株换位

单独隔离 RayFlux，跳过地形速度补绘和顶点采集。2560 × 1440，TAA、阴影、RayFlux、GPUScene 开启。每组 228 帧，包含 26 帧草株换位。

| 纹理 | FPS 关 → 开 | P95 帧时间 ms 关 → 开 | 换位帧完整重建次数 |
|---|---:|---:|---:|
| DDS | 71.24 → 103.72 | 45.88 → 14.01 | 26 → 0 |
| VT | 70.96 → 94.38 | 43.62 → 14.41 | 26 → 0 |

换位帧平均更新量从 4,194,304 格降到 322,771 格。10 对最终画面最大均差 0.204/255，峰值 103，超过 10 级的像素最多约 0.221%。局部差异尚未完全定位，不能只归因为 TAA。

## 地形 Velocity 与 TAA

以下测试恢复完整地形，两端均开启 RayFlux 增量和 VT。沿用 JungleFoliage.j3o，固定模拟步长 1/60 秒，先静止后平移并偏航。每段 120 帧，统计第 49 到 115 帧，排除后续截图读回。

| 配置 | 静止 FPS | 移动 FPS | 移动 P95 ms | 移动 OpaqueVelocityPass CPU 墙钟 ms |
|---|---:|---:|---:|---:|
| 改动前 | 7.99 | 7.79 | 156.73 | 52.84 |
| 只改地形与速度捕获 | 73.59 | 79.80 | 17.98 | 0.13 |
| 同时合并 TAA 历史写入 | 67.50 | 70.62 | 19.29 | 0.16 |

主要收益来自消除每帧 256 块地形的顶点复制、缓冲替换和补绘。静止 48 块在 GBuffer 直接输出速度，移动平均约 46 块，地形补绘均为 0。速度为无抖动当前与上一帧 VP、各自世界矩阵和相同局部顶点算出的 UV 差。第六个颜色附件还保存上帧深度与有效位。纯索引 LOD 切换保留历史，高度修改让对应地块拒绝一帧历史。Forward、可用附件不足或 `taa.setBasePassOutputsVelocity(false)` 会复用地形原顶点走独立通道，传 true 恢复主通道优先。

TAA 在一次 3×3 深度选择后写出颜色与 R32F 深度。交替长测每段统计 235 帧，合并 A、分开、合并 B 的静止 FPS 为 85.98、94.24、94.25，移动 FPS 为 91.10、96.29、92.25。合并的 GPU 计时为 0.120–0.127 ms，分开为 0.143–0.145 ms。合并减少 GPU 时间，但整帧未稳定提升。仅改变历史写入的四对图最大均差 0.000806/255，峰值 44。包含地形改动的移动截图均差 0.095706/255，峰值 111，约 0.260% 像素超过 10 级。

TestForest 的自定义地形需同步 `assets/MatDefs/Jungle/Terrain/PBRTerrain.j3md` 和 `AdvancedPBRTerrain.frag`，并加载匹配的引擎资源。只更新内置材质的实测仍有 256 块补绘。SDK 未构建或启动。

## 可重复验证

在引擎示例运行时类路径上启动以下入口。两种后端各通过 160 次有效性与位移检查，覆盖五个材质、四条渲染路径、两种速度模式，以及静止、移动、高度编辑和历史恢复。另已验证 TAA 边缘、生命周期、GPU 历史与稳定性，及 Vulkan 的 RayFlux 地形着色器轮测。

```text
jme3test.sdf.TestRayFluxTerrain --velocity
jme3test.sdf.TestRayFluxTerrain --velocity --vulkan
jme3test.sdf.TestRayFluxTerrain --vulkan --shader --incremental --verify
jme3test.post.TestTemporalAA --verify
jme3test.post.TestTemporalAA --verify-stability
```
