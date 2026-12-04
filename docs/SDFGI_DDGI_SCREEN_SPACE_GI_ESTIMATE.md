按当前jME已有基础，我估计：1～2周做出可演示原型，6～10周做出可用于实际场景的版本，3～6个月达到比较稳健的工程质量。 这是工作量估算，不是交付时间保证；具体PDF和你指的WebGPU项目还需要完整审阅。

这个估算先限定为：桌面OpenGL计算着色器、静态场景SDF、动态灯光、动态物体接收GI，以及屏幕空间补细节，不包含完整Lumen反射、骨骼物体实时SDF和所有平台支持。
阶段	主要内容	工作量
基础验证	SDF射线命中、表面颜色/法线查询、直接光照查询、调试视图	3～5天
动态DDGI	探针射线更新、辐照度与距离矩、历史融合、探针迁移/分类、更新预算	8～15天
屏幕空间GI	深度追踪、屏幕外回退DDGI、时间积累、去噪、避免重复加光	7～12天
集成与优化	大世界驻留、相机移动、历史失效、材质兼容、显存和GPU预算、SDK配置	10～20天

  

这些阶段会交叉，不能简单逐项相加。

jME目前能省下不少基础建设，但不能直接把现有Probe改成实时更新就完成。 已有RGI、FrameGraph、GPU Scene、模型SDF、表面缓存和Probe采样；还需要验证这些基础是否足以支持稳定的实时命中、着色和增量更新。路线图也明确把这些列为待验证事项。

我会建议第一版采用这条路径：

屏幕空间追踪 → 未命中时使用SDF/DDGI回退 → 时间积累与去噪 → 输出一次间接漫反射。

这里“屏幕空间GI”与DDGI必须共享能量和历史规则，不能把两份GI直接相加。最耗时间的通常是薄墙漏光、相机移动拖影、动态光变化响应、缺失SDF数据，以及植被等特殊几何的处理。

参考实现可以减少算法摸索，但不能省掉这些工程工作。例如Godot官方明确说明，SDFGI支持动态灯光，却不支持动态遮挡物和动态自发光表面；若我们第一版就要求这些能力，范围会明显超过直接参考Godot。Godot SDFGI说明

我的建议是先以6～10周的“可用版”为目标，先保证室内外静态场景＋动态灯光，再扩展动态遮挡和大世界。 WebGPU参考若是Solstice这类Lumen风格实现，可以借鉴其组织方式；但目前尚未确认你具体指哪一个项目，不能把它算成已经可以直接移植的模块。本轮没有改代码。

---

## 参考链接与后续提醒（另附，不属于上方原文）

记录日期：2026-12-04。以上按用户选中的文本原样保存，包括制表符和措辞；工作量是当时估算，计划不代表已实现，也不授权直接开工。

以后开始或恢复 SDFGI、SDF 软件光追、动态 DDGI 或与屏幕空间 GI 融合工作时，先提醒用户阅读本文，并说明以下参考及其适用范围：

- 用户提到的《Godot SDFGI.pdf》：需核对实际提供的文件与版本；此前未逐页审阅。可检索到的同名演讲资料为 Juan Linietsky 的 [Godot SDFGI](https://www.docdroid.net/YNntL0e/godot-sdfgi-pdf)，不能未经核对就认定与用户文件完全一致。
- [Godot 官方 SDFGI 说明](https://docs.godotengine.org/en/stable/tutorials/3d/global_illumination/using_sdfgi.html)：功能边界、动态灯光与动态遮挡限制、级联和质量成本。
- [Godot SDFGI 积分 shader](https://github.com/godotengine/godot/blob/master/servers/rendering/renderer_rd/shaders/environment/sdfgi_integrate.glsl) 与 [预处理 shader](https://github.com/godotengine/godot/blob/master/servers/rendering/renderer_rd/shaders/environment/sdfgi_preprocess.glsl)：作为源码参考，实施前固定版本/提交并完整审查相关 CPU 调度与资源代码。
- [Solstice](https://github.com/SamG-Coder/solstice)：WebGPU / Rust 的 Lumen 风格候选参考。用户尚未确认具体 WebGPU 项目；不得将候选当作已指定参考，或将其宣传描述当作已验证的完整功能。
- 复用本仓库现有八面体辐照度／SH、距离矩、静态 Lightmap＋动态 Probe 契约，并先核对资源驻留、历史失效和更新预算。参见根目录 RENDERING_QUALITY_ROADMAP.md 的阶段四及 DDGI 相关条目。
- 性能验收遵守路线图 P0：分别测量 CPU 提交、GPU 渲染／GI 更新和窗口呈现，不以当前静态 Probe 查询成本推断整套动态 DDGI 成本。
