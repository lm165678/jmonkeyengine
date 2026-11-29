# Lightmap 多贡献方案直接回退记录

日期：2026-11-30。

用户最终要求直接回退本轮为 GI intensity 引入的多贡献 Lightmap 方案，并保留其他 agent 的修复。本次未实现新的强度参数或 Apply / Regen 按钮；手动使用已有 Probe 数据重新合成的按钮仍是后续待办。

## 恢复的代码和含义

以下为本轮撤回涉及的文件，不代表这些文件仍有新增的 Lightmap 修改。

引擎根目录：`M:/Sources/JME3Sources/jmonkeyengine`。

| 文件（相对引擎根目录） | 撤回内容 / 恢复含义 |
| --- | --- |
| jme3-core/src/main/java/com/jme3/environment/gi/GiProbeVolume.java | 删除本轮添加的 Lightmap source UUID 及其序列化。恢复原 intensity 逻辑。 |
| jme3-core/src/main/java/com/jme3/environment/gi/ProbeLightmapAsset.java | 删除逐 Volume ID、强度和贡献纹理数组；恢复原资产格式。 |
| jme3-core/src/main/java/com/jme3/environment/gi/ProbeLightmapRegion.java | 删除单位强度和逐源贡献通道；按原覆盖、过渡和强度构建混合场。 |
| jme3-core/src/main/java/com/jme3/environment/gi/ProbeLightmapBaker.java | 删除逐源贡献的额外烘焙入口；恢复原合成烘焙。 |
| jme3-core/src/main/java/com/jme3/environment/gi/ProbeLightmapControl.java | 删除分层驻留、强度更新和新方向图包装；恢复原加载、释放和绑定。 |
| jme3-core/src/main/java/com/jme3/scene/Geometry.java | 删除贡献纹理数组、gain 和相关材质覆盖；恢复原驻留 Lightmap 绑定。 |
| jme3-core/src/main/java/com/jme3/app/SceneServicesState.java | 删除每帧收集 Volume 强度、更新 Lightmap gains 的工作。 |
| jme3-core/src/main/resources/Common/ShaderLib/GI/ProbeSampling.glsllib | 删除新增宏、纹理数组、贡献采样和累加；恢复原合成图采样。 |
| jme3-core/src/main/resources/Common/MatDefs/Light/ProbeLightmapBake.j3md | 删除逐源烘焙参数及宏。 |
| jme3-core/src/main/resources/Common/MatDefs/Light/Lighting.j3md | 仅删除本轮贡献数组参数和宏；其他 agent 的 VolumetricFogBlend 保留。 |
| jme3-core/src/main/resources/Common/MatDefs/Light/PBRLighting.j3md | 同上，保留其他 agent 的雾效宏。 |
| jme3-core/src/main/resources/Common/MatDefs/Light/PreintegratedSkin.j3md | 删除本轮贡献数组参数和宏。 |
| jme3-examples/build.gradle | 删除本轮 lightmapGiIntensitySmoke 任务。 |

SDK 文件 `M:/Sources/JME3Sources/jmesdk/jme3-core/src/com/jme3/gde/core/scene/ProbeLightmapAssets.java`：删除逐 Volume 贡献烘焙/保存循环和额外包装；恢复原本将混合场烘焙成接收体合成 Lightmap 的逻辑。

本轮新增的 `ProbeLightmapLayers.java`、`ProbeLightmapIntensityTest.java`、`TestLightmapGiIntensity.java` 已删除。没有回退整仓库，没有修改其他 agent 的动画、雾效、ShaderNode、资产浏览器等修复。

原先已有的天空通道、直接光数据和可选方向图等功能保留；本次撤回针对逐 Volume 增加的贡献数据和运行时分层采样。

## 源码与编译验证

- Lightmap 核心、绑定、GI shader、烘焙材质、示例 Gradle 共 10 个文件逐字比较 Git 旧版内容（仅归一化 CRLF/LF）完全一致；SDK ProbeLightmapAssets 也完全一致。另两个材质文件仅保留并行雾效修改，PreintegratedSkin 没有剩余差异。
- 从 Git 旧版单独取出上述 Java 源码，以相同当前依赖编译；得到的 11 个 class 与回退后编译结果逐字节完全一致。
- Java 11 目标的完整 core 编译、SDK ProbeLightmapAssets 定向编译通过。
- 活跃源码未发现本轮新增的贡献字段、gain 宏或逐源烘焙入口。
- 比较基线取自本轮之前已有的 Lightmap 文件；其余 agent 的当前实现和依赖在比较两侧保持一致。不是将整个工程切回旧 HEAD。

## 画面与性能实测

Windows / RTX 5080 / OpenGL 4.3，TestScene2，640×320，Forward、GPU Scene，原有后处理。隔离离屏进程运行，不启动 SDK，不修改原场景文件。每轮等待 Probe 流送后预热 240 帧，采样 1208 帧；按旧版 A、回退 A、回退 B、旧版 B 顺序运行。每轮末尾读取 8 个 RGBA32F TAA 相位。

四轮的 8 个相位像素哈希集合完全相同，浮点像素逐字节一致。

| 轮次 | CPU 提交区间中位 ms | GPU 中位 ms | 等待 GPU 完成后的区间中位 ms | 区间 P95 ms | 区间换算 FPS |
| --- | ---: | ---: | ---: | ---: | ---: |
| 旧版 A | 4.662100 | 1.199008 | 5.214200 | 7.958700 | 191.78 |
| 回退 A | 5.471600 | 1.365344 | 6.018600 | 8.395800 | 166.15 |
| 回退 B | 6.448700 | 1.834880 | 7.044800 | 9.678100 | 141.95 |
| 旧版 B | 5.811600 | 1.409728 | 6.369500 | 8.920300 | 157.00 |

计时从 simpleUpdate 至主视口 postFrame，并通过 glFinish 等待 GPU；不包含完整应用更新、窗口呈现或所有帧尾工作。表中 FPS 是该区间换算值，不是游戏窗口帧率。按路线图 P0 将 CPU、GPU 与呈现区分报告。

**性能验收结论：尚不能证明实际帧率差不超过用户要求的 1–3 FPS。** 同一旧版自身就存在明显轮次波动，两侧相关字节码完全相同，不能将该波动直接归因于 Lightmap 代码，也不能隐去波动并声称性能验收通过。需要稳定负载环境下对完整游戏窗口重新测量。回退本身没有留下本轮新增的运行时工作。

## 原有功能回归

TestProbeLightmap 在 Forward、TiledDeferredGPU 下通过接缝开关、连续覆盖、LOD/Static/Dynamic、无 Volume 时的驻留图、烘焙流送、显式 mip 开关和旧图兼容检查。

未改动的测试原版首先在 mip policy 0 超时：夹具要求默认 mip 关闭，但当前并行改动的默认值已经开启。仅在忽略的临时诊断副本中显式设置 mip=false、directional=false 后，全部检查通过。没有修改实际 WorldSettings 默认值或原测试源码来掩盖该不匹配。

证据在忽略目录 `build/lightmap-rollback/`：audit.json、sdk-audit.json、class-audit.json、pixels-audit.txt、四轮日志/浮点像素、smoke.log、smoke-explicit.log 和编译日志。前一套已否决原型的构建产物仍在忽略目录 build/lightmap-intensity；回退验证优先使用重新编译的 current-core，没有沿用原型 core 类。

未导出、构建、安装或启动 SDK，未提交或推送本轮回退。用户需自行重新构建所使用的运行产物，才能让安装版本反映源码回退。
