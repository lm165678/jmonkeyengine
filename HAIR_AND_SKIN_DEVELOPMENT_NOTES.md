**头发先做写实 Hair Cards，主角特写再加 Strand Hair。皮肤保留现有预积分方案，再加可切换的屏幕空间 SSS。** 这两条路线都能给普通角色保留较低的渲染成本，同时给近景角色更好的表现。

## 头发渲染参考

| 项目 | 最值得参考的部分 |
|---|---|
| [Unity HDRP Hair 材质源码](https://github.com/Unity-Technologies/Graphics/tree/master/Packages/com.unity.render-pipelines.high-definition/Runtime/Material/Hair) | **适合先做 Hair Cards**。看发丝切线、各向异性高光和透射。卡片可以用现有蒙皮网格流程，重点解决发梢边缘、重叠绘制和运动闪烁。 |
| [TressFX-OpenGL](https://github.com/Scthe/TressFX-OpenGL) | **最贴近 JME 当前的 OpenGL 后端**。可以直接看 GLSL 怎样组织发丝渲染和模拟，适合拿来验证独立发丝管线。 |
| [AMD TressFX](https://github.com/GPUOpen-Effects/TressFX) | **完整发丝系统参考**。适合研究 GPU 模拟、引导发丝与跟随发丝、透明合成和阴影。官方库面向 DX12/Vulkan，移植到 JME 的工作量比做 Hair Cards 大。 |
| [Unity Demo Team Hair](https://github.com/Unity-Technologies/com.unity.demoteam.hair) | **适合参考资产链路**。看如何导入 Alembic Groom、将发根绑定到蒙皮网格，再进行模拟和渲染。 |

性能上，我会参照 **近景发丝、中景卡片、远景简化网格** 的分档。卡片也可能被大量透明层拖慢，验收时要看屏幕覆盖和重叠绘制。发丝还要分别测模拟、阴影和合成的 GPU 毫秒，沿用路线图的 Windows 呈现基线，把窗口呈现等待拆开。 [UE Groom 性能与分档](https://dev.epicgames.com/documentation/unreal-engine/groom-scalability-and-performance-with-unreal-engine)

## 皮肤升级

**可分离 SSS（Separable Subsurface Scattering）值得做，尤其是面部近景。** 当前 JME 的预积分皮肤用 LUT 根据入射角和曲率近似散射，每个着色点独立求值。屏幕空间 SSS 会让相邻皮肤像素之间交换漫反射能量，所以鼻翼、脸颊和阴影边缘的过渡更自然。可分离版本把二维扩散近似成横向和纵向两遍，第一版可以直接参考论文作者的实现。 [Separable SSS 源码](https://github.com/iryoku/separable-sss)

接到 JME 时，我会优先做三件事：

1. **把皮肤漫反射与高光分开。** 在线性 HDR、Tone Mapping 之前扩散皮肤漫反射，保留原始高光和毛孔法线。
2. **用散射 Profile 控制扩散距离。** 结合深度、法线和皮肤标记限制采样，避免脸颊的亮度串到眼球、头发或背景。耳朵逆光透射再用厚度数据单独处理。 [Unity HDRP Diffusion Profile](https://github.com/Unity-Technologies/Graphics/blob/master/Packages/com.unity.render-pipelines.high-definition/Documentation~/skin-and-diffusive-surfaces-subsurface-scattering.md)
3. **预积分和屏幕空间 SSS 做成质量档切换。** 同一份漫反射只走一套扩散。先用两遍可分离实现验证画质和开销，特写还需要更准确的衰减轮廓时，再参考 UE 的 Burley Subsurface Profile。 [UE Subsurface Profile](https://dev.epicgames.com/documentation/unreal-engine/subsurface-profile-shading-model-in-unreal-engine)

JME 路线图里已经有**可分离 SSS** 和 **毛发分级** 的待办。现阶段最实用的组合是 **Hair Cards + 预积分皮肤作为常规档，近景角色启用屏幕空间 SSS，只有特写角色再上发丝**。 [JME 渲染路线图](D:/MyWorks/Jme3/Sources/jmonkeyengine/RENDERING_QUALITY_ROADMAP.md)

---

## 用户

这个如果集成进来，需要做哪些？单独根据场景内容是否包含这类物体动态增加pass？还有它主要是物理模拟还是渲染模拟？应该是物理模拟吧？所以渲染逻辑不用改？

## 用户

我感觉绘制可以不用改jme，主要是模拟部分才是TressFX的核心吧

## Codex

可以先只接 TressFX 的**物理模拟**，保留 JME 现有绘制。前提是第一版仍用发片（Hair Cards）显示，或者只让马尾、刘海这类局部头发摆动。

关键是**模拟输出怎么喂给现有绘制**。TressFX 算出来的是一根根引导发丝上各个点的位置。JME 现有发片画的是网格，两者之间需要一层绑定，让发片顶点跟着附近的引导发丝变形。材质、透明队列以及 Forward、Deferred 的主体流程都可以沿用。GPU 模拟的结果可以直接留在 GPU 上，由发片的顶点着色器读取，避免每帧回读 CPU。

**FrameGraph 可以按需加 `HairSimulation` Pass。** 先更新角色骨骼和发根，再做头发模拟，之后由需要绘制头发的视图读取结果。同一个角色每帧只模拟一次，主视图和其他视图共用结果。场景里没有启用物理发丝的角色时，跳过这个 Pass。仅接模拟时，也就没有必要为头发增加透明合成 Pass。

TressFX 本身同时包含**模拟和绘制**。OpenGL 移植版用了胶囊碰撞和逐像素链表透明合成，项目也明确列了尚未实现的蒙皮绑定、阴影和高质量抗锯齿。如果以后要直接画成千上万根发丝，再单独接发丝着色、覆盖率和透明合成。那是下一阶段的渲染工作。 [TressFX-OpenGL 项目说明](https://github.com/Scthe/TressFX-OpenGL#what-is-this)

我会先用**一个带马尾的蒙皮角色**验证发根跟随、碰撞和发片变形。测性能时沿用路线图里的 Windows 呈现基线，分别记录模拟 GPU 耗时、绘制耗时和窗口呈现等待。

---

## 用户

先别改，告诉我TressFX如果完整接入效果，流程上jme是要怎么处理

## 用户

TressFXOpenGL是开源的吗？核心代码都存在？还是说只有dll？

## Codex

**TressFX-OpenGL 是 MIT 开源的，已实现的核心代码都在仓库里。** 有 C++ 宿主代码、GLSL 发丝模拟 Compute Shader，以及逐像素链表透明渲染的构建和合成 Shader。JME 可以移植这些 Shader，再用 Java 和现有 Renderer 管理 GPU 资源，无需依赖 TressFX DLL。README 提到的 `GLSLCompiler.exe` 是可选的 Shader 编译检查工具。 [TressFX-OpenGL 源码与构建说明](https://github.com/Scthe/TressFX-OpenGL#usage)

**完整效果还需要参考 AMD 官方源码。** 这个 OpenGL 移植版实现了基础发丝模拟、胶囊碰撞和逐像素链表透明合成。角色蒙皮绑定、SDF 碰撞、毛发阴影、ShortCut 透明合成和高质量抗锯齿都属于它列出的缺项。可以用移植版参考 GLSL，在完整功能上参考 AMD 的模拟、发丝着色和阴影实现。 [OpenGL 移植版的功能范围](https://github.com/Scthe/TressFX-OpenGL#what-is-this) · [AMD TressFX 官方源码](https://github.com/GPUOpen-Effects/TressFX)

### 完整接进 JME 后，一帧怎么跑

1. **加载和绑定头发。** 角色加载时读取发丝资产，把发根绑到骨骼或头皮网格。每帧先更新角色动画，再更新发根和碰撞体的位置。
2. **GPU 模拟。** `HairSimulation` 用 Compute Shader 更新引导发丝，处理惯性、风、长度约束和碰撞，再更新跟随发丝。当前帧和上一帧的位置都留在 GPU 上。同一角色每帧模拟一次，各视图和阴影共用结果。
3. **阴影和不透明场景。** 需要投影的头发进入对应光源的毛发阴影 Pass。场景主体照常走 Forward 或 Deferred，产出场景深度和 HDR 颜色。
4. **发丝绘制与合成。** 独立的 `HairRender` Pass 读取发丝位置和切线，用场景深度挡掉被墙、脸等不透明物体遮住的部分，再做发丝高光和透明覆盖。`HairResolve` 将结果合成到 HDR 画面。启用 TAA 时，还要提供发丝运动矢量和覆盖率，让历史采样能跟上发丝运动。 [AMD TressFX 集成流程](https://gpuopen.com/download/TressFX5.0_DeveloperGuide.pdf#page=13)

**FrameGraph 可以按需加这些 Pass。** 每个视图有可见发丝时才加绘制和合成，有投影需求时才加毛发阴影。模拟按角色的活跃状态调度，不能只看主相机里是否可见，否则角色重新入镜时可能出现头发跳动。

所以你的判断对了一半。**只要发片跟着物理摆动，可以沿用 JME 的现有绘制。要完整显示 TressFX 的逐根发丝效果，就需要新增独立的毛发渲染阶段。** 这个阶段可以共用于 Forward 和 Deferred，直接接场景深度和 HDR 颜色，GBuffer 无需为毛发扩通道。

---

## 用户

那么在编辑器阶段，如何可视化创建或配置这样的资产呢？应该要思考一下

## Codex

我建议第一版在 **SceneComposer 里加一个毛发组件，再给毛发资产一个独立的预览编辑器**。SceneComposer 负责把头发装到角色上、检查绑定和碰撞。毛发资产编辑器负责材质、模拟参数和 LOD，同一个发型可以被多个角色实例引用。

### 在 SDK 里的实际操作

1. **创建或导入毛发。** 右键角色，选择「添加毛发」。可以导入 TressFX `.tfx`，有 `.tfxbone` 时一并导入绑定数据。SDK 也可以提供「从头皮生成」入口，让用户选头皮区域，在视口点几根引导线，调整长度、方向和密度，实时生成跟随发丝。这个入口适合做短毛、马尾和简单发束。复杂发型可以在 Blender 或 Maya 梳理好再导入。 [AMD TressFX 导出流程](https://gpuopen.com/download/TressFX5.0_DeveloperGuide.pdf#page=38)
2. **绑定到角色。** 选中头皮网格后点「生成发根绑定」。视口里可以显示发根、绑定到的三角形以及没绑成功的点。播放一个转头动画，就能看出发根是否滑动、漂浮，或绑到了错误的表面。 [Unreal Groom 绑定预览](https://dev.epicgames.com/documentation/en-us/unreal-engine/setting-up-bindings-for-grooms-in-unreal-engine)
3. **调试物理。** 在视口里给头、颈和肩布置胶囊碰撞体，拖动手柄改大小和位置。面板里按发束组设置刚度、阻尼和风响应，提供播放、暂停、单步和重置。预览可以切换「引导发丝」「全部发丝」「碰撞体」，方便看清穿模是发生在引导线，还是跟随发丝插值之后。
4. **调材质与 LOD。** 预览里切换正面光、侧光和逆光，调发色、粗糙度和发丝宽度。LOD 可以自动随屏幕尺寸切换，也可以手动锁定某一级，比较近景发丝、中景低密度发丝和远景发片的轮廓。 [Unreal Groom 资产编辑器](https://dev.epicgames.com/documentation/en-us/unreal-engine/groom-asset-editor-user-guide-in-unreal-engine)

保存上，我建议把**发型曲线、分组、材质和默认参数**存成可复用的毛发资产。角色 `.j3o` 保存对资产的引用，以及这具角色专用的发根绑定、碰撞体和实例参数。修改刚度或材质可以实时预览。换头皮拓扑或重导入发根位置时，SDK 提示重建绑定。

第一版可以拿一个带马尾的角色走通 **导入 → 绑定 → 播放动画 → 调碰撞 → 保存并重新打开**。这条链路也能用来验证以后在 SDK 内生成的发型。

---

## 用户

我觉得TressFX这部分集成可以放到后续完善动画物理IK等功能开发时，一块开发，而且MIT开源是允许免费商用吗？

## 用户

先别改代码哦

## Codex

可以，把 TressFX 放到后续**角色动画、物理和 IK**阶段一起开发很合适。这次只讨论方案，代码和文档都没改。

它们可以共用角色姿态和碰撞体。每帧先完成动画混合和 IK，拿到最终骨骼姿态，再用它更新发根和头、颈、肩的碰撞体，最后运行毛发模拟。**毛发读取 IK 的结果，毛发求解器可以独立运行。** SDK 也可以复用同一个角色动画预览来调试发根绑定、穿模和头发摆动。

**MIT 允许免费商用。** TressFX-OpenGL 和 AMD 官方 TressFX 的 MIT 授权代码都可以修改、集成到闭源引擎，也可以随付费游戏发布，无需支付许可费或公开游戏源码。分发时，保留所用代码的原版权声明和 MIT 许可文本即可，通常放在发布包的 `THIRD_PARTY_NOTICES` 里。示例模型、纹理等资产要单独核对授权，例如 OpenGL 仓库里的 Sintel 模型另标有 CC 许可。 [MIT 许可原文](https://opensource.org/license/mit) · [TressFX-OpenGL 许可说明](https://github.com/Scthe/TressFX-OpenGL#licencing) · [AMD TressFX](https://gpuopen.com/tressfx/)

找到了！之前关于 TressFX 的讨论已经在 2026 年 12 月 3 日归档到引擎仓库，提交为 6c19515ac。
- [完整聊天记录及开发方案](/D:/MyWorks/Jme3/Sources/jmonkeyengine/HAIR_AND_SKIN_DEVELOPMENT_NOTES.md)
- [渲染开发路线图 (line 790)](/D:/MyWorks/Jme3/Sources/jmonkeyengine/RENDERING_QUALITY_ROADMAP.md:790)
- 你的 TressFX-OpenGL Fork
- 原始上游仓库
已确认你的仓库 Fork 自上述上游项目，许可证为 MIT。
一、当时确定的开发方向
你当时提出了两个重要想法：
我感觉绘制可以不用改jme，主要是模拟部分才是TressFX的核心吧

我觉得TressFX这部分集成可以放到后续完善动画物理IK等功能开发时，一块开发。

因此，当时讨论的方案分为两个阶段。
功能	第一阶段	第二阶段
头发表现	Hair Cards 发片	Strand Hair 逐根发丝
物理模拟	GPU 引导发丝模拟	引导发丝与跟随发丝
绘制方式	复用现有网格绘制	独立发丝渲染管线
碰撞	胶囊碰撞	胶囊及 SDF 碰撞
透明处理	现有透明队列	PPLL / ShortCut
阴影	复用现有阴影路径	专用毛发阴影
适用对象	普通角色、马尾、刘海	主角、近景、特写
二、TressFX-OpenGL 可以移植哪些内容
根据当时的源码评估：
功能	OpenGL 移植版
C++ 宿主源码	✅
GLSL Compute Shader	✅
GPU 发丝物理模拟	✅
胶囊碰撞	✅
发丝绘制	✅
PPLL 逐像素链表透明合成	✅
角色蒙皮绑定	待补充
SDF 碰撞	待补充
毛发阴影	待补充
ShortCut 透明合成	待补充
高质量抗锯齿	待补充
当时建议直接参考和移植 GLSL，使用 Java 和 jME3 现有 Renderer 管理资源，无需依赖 TressFX DLL，也无需专门增加 JNI。

缺失功能可以进一步参考 AMD 官方 TressFX。
三、如何接入 jME3 的 FrameGraph
当时讨论的完整执行流程如下。
```mermaid
flowchart TD
    A[角色动画混合] --> B[IK 求解]
    B --> C[更新骨骼和发根]
    C --> D[更新头颈肩碰撞体]
    D --> E[HairSimulation]
    E --> F[HairShadow]
    E --> G[Forward / Deferred]
    F --> G
    G --> H[HairRender]
    E --> H
    H --> I[HairResolve]
    I --> J[TAA / FSR]
    J --> K[后处理与输出]
```
计划新增的 Pass：
Pass	作用	启用条件
HairSimulation	GPU 发丝模拟、风力、约束、碰撞	存在活跃毛发组件
HairShadow	毛发阴影	存在需要投影的毛发
HairRender	发丝绘制、着色、透明覆盖	当前视口存在可见发丝
HairResolve	透明合成到 HDR 场景	启用独立发丝渲染
当时还讨论了几个重要原则：
- 场景没有毛发组件时，动态跳过相关 Pass。
- 同一个角色每帧只模拟一次，各个视口与阴影共享结果。
- 模拟结果保留在 GPU，避免每帧回读 CPU。
- Forward 和 Deferred 共用独立发丝渲染阶段。
- GBuffer 无需额外增加毛发通道。
- 为 TAA、FSR 提供运动矢量和覆盖率。
- 角色离开主相机后，合理降低模拟频率，避免重新入镜时头发突然跳动。
如果第一版只做物理驱动的 Hair Cards，则只需要新增 HairSimulation Pass，再让发片顶点着色器读取模拟结果。
四、与动画、物理、IK 一起开发
这是你当时明确希望安排的开发顺序。

每帧按照以下顺序运行：
1. 角色骨骼动画。
2. 动画混合。
3. IK 求解。
4. 获取最终骨骼姿态。
5. 更新头皮绑定和发根位置。
6. 更新头部、颈部、肩部碰撞体。
7. GPU 毛发物理模拟。
8. 绘制头发。
可以共用角色骨骼姿态、碰撞体以及 SDK 动画预览功能。毛发求解器保持独立，读取 IK 完成后的结果。
五、SDK 可视化编辑器设计
当时建议增加两个编辑入口。
1. SceneComposer 毛发组件
右键角色 → 添加毛发。

支持：
- 导入 .tfx 发丝资产。
- 导入 .tfxbone 骨骼绑定数据。
- 选择头皮网格。
- 自动生成发根绑定。
- 可视化显示绑定失败的发根。
- 编辑头部、颈部、肩部胶囊碰撞体。
- 播放角色动画并实时观察毛发运动。
2. 独立 Hair Asset Editor
模块	编辑内容
发型生成	头皮区域、引导线、长度、方向、密度
物理	刚度、阻尼、惯性、风力响应
碰撞	胶囊大小、位置、绑定骨骼
材质	发色、粗糙度、发丝宽度、各向异性高光、透射
LOD	发丝密度、切换距离、发片回退
调试	播放、暂停、单步、重置、显示引导发丝
还讨论过直接在 SDK 里从头皮生成简单发型，例如短毛、马尾、简单发束。复杂发型由 Blender 或 Maya 制作后导入。

资产保存方面：
- 独立毛发资产保存发型曲线、分组、材质、默认模拟参数，允许多个角色复用。
- 角色 J3O 保存毛发资产引用、角色专用发根绑定、碰撞体和实例参数。
六、头发 LOD 与性能优化
当时建议采用多种几何表示。
距离	渲染方式
特写	高密度 Strand Hair
近景	降低密度的 Strand Hair
中景	Hair Cards
远景	简化头发网格
性能验收分别统计：
- 毛发物理模拟 GPU 耗时。
- 发丝绘制和透明合成耗时。
- 毛发阴影耗时。
- 显存占用和透明过度绘制。
- 多角色同时模拟的成本。
- TAA 下的闪烁、拖影和稳定性。
沿用路线图 P0 Windows 呈现基线，分别统计 CPU 提交、GPU 渲染和窗口呈现等待。
七、当时收集的参考项目
项目	参考目的
你的 TressFX-OpenGL	GLSL 模拟和独立发丝渲染
AMD TressFX	完整 GPU 毛发系统
TressFX 5	新版模拟与渲染
Unity HDRP Hair	写实发片材质
Unity Demo Team Hair	Groom 导入、发根绑定和模拟
UE Groom	LOD、发片和发丝切换
NVIDIA Shells and Fins	动物短毛和轮廓毛发
另外还有动物中长毛、狼、狐狸、老鹰羽毛的混合渲染方案，以及配套的可分离屏幕空间皮肤散射 SSSS 待办。
八、当前开发状态
TressFX 仍处于方案规划阶段。 我检查了当前引擎源码，尚未发现对应的 TressFX 集成实现。

当时建议第一个验收案例选择一个带马尾的蒙皮角色，完整走通：

导入毛发 → 发根绑定 → 骨骼动画 → IK → GPU 物理模拟 → 碰撞 → 发片变形 → 保存并重新加载。

这也是后续最适合接续开发的起点。

Hair Cards  和Hair Groom区别
用时 2m 21s
Hair Cards 是一种头发的几何表现方式，Hair Groom 是一套毛发造型和数据描述体系。

平时大家说的 Groom 头发，通常指基于真实发丝曲线的 Strand Hair。严格来说，Groom 资产也可以包含 Hair Cards。
一、直观区别
假设一个角色有 10 万根头发。
Hair Cards（发片）
使用几十到几百张带有头发纹理的曲面网格，模拟大量发丝。
       一张发片 Mesh
     ┌─────────────┐
     │ ╲╲╲╲╲╲╲╲╲╲  │
     │  ╲╲╲╲╲╲╲╲╲ │
     │   ╲╲╲╲╲╲╲╲ │
     │    ╲╲╲╲╲╲  │
     └─────────────┘
        头发纹理
看起来有很多根头发，实际绘制的是三角形网格，发丝细节主要来自纹理。

常用纹理包括：
- BaseColor
- Alpha / Opacity
- Normal
- Flow / Tangent（发丝方向）
- Root / Tip（发根与发梢）
- Depth
- Ambient Occlusion
Strand Hair（逐根发丝）
每根头发由一系列空间控制点描述。
       ●    ●    ●    ●     发根
       │    │    │    │
       ●    ●    ●    ●
        ╲    ╲    ╲    ╲
         ●    ●    ●    ●
          ╲    ╲    ╲    ╲
           ●    ●    ●    ●  发梢
每根发丝拥有独立的空间位置、方向、粗细等属性，渲染时可以根据曲线生成具有宽度的细条几何。

TressFX 主要针对这种表现形式。
二、详细对比
对比项	Hair Cards	Strand Hair
几何结构	三角形网格	发丝曲线
发丝细节	主要来自纹理	来自独立曲线
美术制作	制作发片、排列发束	Groom 梳理毛发
资产格式	FBX、glTF、J3O 等	Alembic、TFX 等
发丝方向	切线或 Flow Map	根据曲线计算
物理模拟	骨骼、弹簧、引导线	GPU 引导发丝模拟
透明处理	Alpha Test、Alpha Blend 等	覆盖率、PPLL、ShortCut 等
阴影	常规阴影方案可用	通常需要专门优化
近距离表现	容易看出片状结构	能表现独立发丝
几何开销	较低	较高
主要性能瓶颈	透明过度绘制	模拟、几何、透明合成、阴影
jME3 接入难度	较低	较高
移动端适用性	较好	通常受限
具体性能仍取决于发型密度、屏幕覆盖率和渲染实现。
三、Hair Groom 到底是什么？
Groom 可以理解为一个完整的毛发资产。

例如设计一个 HairGroom 资产，可以包含以下内容。
HairGroom
│
├── HairGroups          毛发分组
│   ├── Bangs           刘海
│   ├── Ponytail        马尾
│   └── SideHair        两侧头发
│
├── GuideStrands        引导发丝
├── RenderStrands       渲染发丝
├── RootBinding         发根绑定
├── HairMaterials       毛发材质
├── SimulationSettings  物理参数
│
└── LOD
    ├── LOD0            高密度真实发丝
    ├── LOD1            低密度真实发丝
    ├── LOD2            Hair Cards
    └── LOD3            简化 Mesh
同一个 Groom 可以在不同 LOD 下使用不同的几何表示。

Epic 的官方文档也明确支持 Groom 使用 Strands、Cards 和 Meshes，并允许使用引导发丝驱动发片网格变形。Groom Cards and Meshes

本机目前无法访问存放 UE4.27 源码的 H 盘，因此这里引用的是官方概念文档，尚未核对 UE4.27 的具体实现。
四、Hair Cards 能不能使用 TressFX 物理模拟？
完全可以。这也是我们之前讨论过的方案。

例如一个马尾有以下数据，数量仅为设计示例。
- 100 根引导发丝。
- 20,000 根渲染发丝。
- 200 张发片。
物理系统只需要模拟这 100 根引导发丝，然后根据不同 LOD 驱动对应的绘制数据。
```mermaid
flowchart TD
    A[角色骨骼动画与 IK] --> B[更新发根和碰撞体]
    B --> C[TressFX GPU 物理模拟]
    C --> D[100 根引导发丝]
    D --> E[插值生成 20000 根渲染发丝]
    D --> F[驱动 200 张发片变形]
    D --> G[驱动简化网格]
    E --> H[Strand Hair 渲染]
    F --> I[普通 Mesh 渲染]
    G --> I
```
这样物理模拟可以独立于最终的渲染方式。

当然，引导发丝与发片顶点之间的绑定、插值和变形逻辑需要我们自己实现。
五、如果在 jME3 中设计，我建议这样组织
做一个统一的 Groom 系统，TressFX 作为其中的物理模拟实现和发丝渲染参考。
com.jme3.hair
│
├── HairGroom
├── HairGroup
├── HairControl
├── HairBinding
├── HairLod
│
├── simulation
│   ├── HairSimulation
│   ├── TressFXSimulation
│   └── HairCollision
│
├── rendering
│   ├── HairCardsRenderer
│   ├── HairStrandsRenderer
│   └── HairMeshRenderer
│
└── asset
    ├── TfxLoader
    └── GroomLoader
以上是建议的架构，尚未实现。

开发时可以分三个阶段。
阶段	开发内容
第一阶段	写实 Hair Cards 材质、各向异性高光、透射、透明边缘
第二阶段	Groom 数据结构、TressFX GPU 模拟、碰撞、发根绑定、驱动发片
第三阶段	真实发丝绘制、独立阴影、OIT 透明合成、自动 LOD
我比较推荐从一开始就按 Groom 的资产架构设计，即使第一版只支持 Hair Cards。 这样以后接入 TressFX、真实发丝渲染、动物长毛、眉毛、胡须等功能时，可以共享资产、物理和 LOD 系统，减少后续重构。

还有几个问题，如果要实现HairRender和相关HairPass，会修改VulkanDrv吗？可以不修改VulkanDrv（或尽量不修改）吗？担心影响之前VulkanDrv的优化性能
用时 3m 53s
可以。我建议将 VulkanDrv 零修改作为 Hair 系统第一版的设计目标。 我刚检查了你当前 dev_opt_12_15 分支的源码，现有 RGI 接口已经具备实现大部分毛发模拟和渲染所需的能力。

尤其是你之前花了大量时间优化的 Vulkan 绘制复用、PSO 缓存、Descriptor 缓存和并行命令录制，完全可以作为已有基础设施继续使用。
一、哪些功能需要修改 VulkanDrv？
功能	预计修改 VulkanDrv	实现方式
Hair Cards	无需	现有 Mesh、Material
毛发各向异性高光	无需	独立 J3MD、GLSL
HairSimulation	无需	Compute Shader、SSBO
GPU 风力、重力、惯性	无需	Compute Shader
胶囊碰撞	无需	Compute Shader
引导发丝插值	无需	Compute Shader
GPU 驱动发片变形	无需	Vertex Shader 读取 SSBO
HairRender	预计无需	顶点着色器展开为三角形
HairShadow	预计无需	现有深度渲染能力
HairResolve	预计无需	全屏绘制、SSBO
PPLL 透明合成	有条件无需	使用全 SSBO 实现
ShortCut 透明合成	需要进一步评估	取决于具体资源与混合需求
FrameGraph 动态增加 Pass	无需	引擎上层调度
SDK 毛发编辑器	无需	SDK 模块
这里是根据当前源码做出的可行性评估，完整毛发管线还需要原生验证。
二、现有 VulkanDrv 已经具备哪些能力？
我检查后发现，你现在的 Vulkan 后端已经具备以下基础。
1. Compute Shader 和 SSBO
已经支持 GPU 计算、存储缓冲区读写、计算结果供后续绘制使用。

可以直接用于：
- 发丝位置更新。
- 长度约束。
- 局部形状约束。
- 风力模拟。
- 碰撞检测。
- 跟随发丝生成。
现有 TestRGIComputeBuffers 和 TestRGIMaterialCompute 已经验证了相关的基础能力。

[现有 Vulkan Compute 验证记录 (line 645)](/D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-vulkan/README.md:645)
2. Fragment Shader 原子操作
当前 VulkanDrv 已经检查并启用了设备支持的：
fragmentStoresAndAtomics
vertexPipelineStoresAndAtomics
这对于实现毛发透明合成非常重要。

[VulkanDrv.java (line 2601)](/D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-vulkan/src/main/java/com/jme3/renderer/vulkan/VulkanDrv.java:2601)
3. GPU 内存同步
现有接口已经支持：
RGIResourceBarrier(...)
FrameGraph 也已经能够声明：
- STORAGE_BUFFER
- STORAGE_IMAGE
- VERTEX_BUFFER
- SAMPLED_TEXTURE
- INDIRECT_COMMAND
因此，毛发计算和绘制之间的 GPU 数据依赖，可以通过现有机制表达。

[ResourceAccess.java (line 50)](/D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/java/com/jme3/renderer/framegraph/ResourceAccess.java:50) · [VulkanDrv.java (line 2287)](/D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-vulkan/src/main/java/com/jme3/renderer/vulkan/VulkanDrv.java:2287)
三、最有可能涉及驱动修改的是 PPLL
TressFX-OpenGL 使用的 PPLL（Per-Pixel Linked List，逐像素链表），是实现顺序无关透明渲染 OIT 的一种方案。

传统 OpenGL 实现可能使用：
imageAtomicExchange(...)
atomicCounterIncrement(...)
当前 Vulkan 后端的 Shader Reflection 对图形阶段的 Storage Image 有限制，直接照搬这类 Shader 可能需要扩展后端。

[VulkanShaderReflection.java (line 320)](/D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-vulkan/src/main/java/com/jme3/renderer/vulkan/VulkanShaderReflection.java:320)

我建议改成完全基于 SSBO 的 PPLL 实现。
HairHeadBuffer
    每个屏幕像素对应一个链表头索引

HairNodeBuffer
    存储发丝片元的颜色、深度、透明度、下一节点

HairCounterBuffer
    存储已分配节点数和溢出统计
片元着色器的核心逻辑可以类似这样：
uint index = atomicAdd(nodeCounter, 1u);

if (index < maxNodes) {
    uint previous = atomicExchange(
        headPointers[pixelIndex],
        index
    );

    nodes[index].color = hairColor;
    nodes[index].depth = gl_FragCoord.z;
    nodes[index].next = previous;
}
随后在 HairResolve 中读取链表，排序并合成颜色。实际实现还要处理容量溢出、深度测试、内存屏障和节点预算。
而且你现在的 VT 已经有类似的实现先例
之前实现的 VT/PageOverlay 已经使用：
uint mark = atomicExchange(
    vtDebugPixels[pixel.y * vtDebugSize.x + pixel.x],
    0u
);
它通过 Fragment Shader 原子读写 SSBO，再在后处理前完成合成。

这部分已经在 RTX 5080 的 OpenGL 和 Vulkan 上通过了实际画面验证，当时没有修改驱动。

[PageOverlay.frag (line 15)](/D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-virtual-texturing/src/main/resources/VirtualTexture/PageOverlay.frag:15) · [验证记录 (line 185)](/D:/MyWorks/Jme3/Sources/jmonkeyengine/DEV_HANDOFF.md:185)

这为完全基于 SSBO 的毛发透明合成提供了可行基础。
四、我建议的模块架构
可以像现有 jme3-virtual-texturing 一样，新增独立模块。
jme3-hair
│
├── HairAppState
├── HairManager
├── HairControl
├── HairGroom
│
├── simulation
│   ├── HairSimulation
│   ├── HairSolver
│   └── HairCollision
│
├── rendering
│   ├── HairRenderer
│   ├── HairCardsRenderer
│   ├── HairStrandsRenderer
│   └── HairResources
│
├── passes
│   ├── HairSimulationPass
│   ├── HairShadowPass
│   ├── HairClearPass
│   ├── HairRenderPass
│   └── HairResolvePass
│
└── resources
    ├── HairCards.j3md
    ├── HairSimulation.j3md
    ├── HairRender.j3md
    ├── HairResolve.j3md
    └── Shaders
整体关系如下。
```mermaid
flowchart TD
    A[jme3-hair] --> B[FrameGraph]
    A --> C[Material / J3MD / GLSL]
    B --> D[Renderer / RGI]
    C --> D
    D --> E[OpenGLDrv]
    D --> F[VulkanDrv]

    style A fill:#266a4c,color:#fff
    style B fill:#305e95,color:#fff
    style E fill:#555,color:#fff
    style F fill:#555,color:#fff
```
Hair 模块只调用公共渲染接口，OpenGL 和 Vulkan 共用同一套上层实现。

jme3-core 可能需要少量通用的 FrameGraph 扩展接口，因为当前 ManagedShadows 早于 SceneProcessor.appendPostQueuePasses，毛发模拟需要安排在阴影读取之前。

[RenderManager.java (line 2304)](/D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/java/com/jme3/renderer/RenderManager.java:2304)
五、如何保护之前 VulkanDrv 的性能优化？
即使 VulkanDrv 一行代码都不改，上层设计不合理也可能造成性能回退。 这一点尤其需要注意。

你现有的 Vulkan 优化中，部分绘制复用路径会对可写 Storage Buffer、Storage Image 走常规准备流程。

[VulkanLegacyAdapter.java (line 2519)](/D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-vulkan/src/main/java/com/jme3/renderer/vulkan/VulkanLegacyAdapter.java:2519)

因此建议遵守下面的设计约束。
1. 毛发资源完全独立
只有 Hair 材质声明毛发相关 SSBO。

避免给所有 PBRLighting、Lighting 材质统一添加：
HairNodeBuffer
HairHeadBuffer
HairSimulationBuffer
否则可能影响普通材质的绘制记录复用。
2. 没有毛发时不创建额外资源
项目	未启用 Hair	启用 Hair
Hair Pass	0	按需创建
Hair SSBO	0	按需分配
Hair Shader 编译	0	按需编译
Hair PSO	0	独立缓存
毛发模拟	无	每个活跃角色每帧一次
普通材质 Shader 变体	保持现有配置	保持现有配置
普通场景遍历	沿用现有流程	通过组件注册管理毛发
尤其避免每帧遍历所有 Geometry 判断是否包含毛发。
3. 保留现有 Vulkan 优化机制
重点保护：
- Retained Geometry
- Retained Material Draws
- Prepared Draw Cache
- Draw Sequence Replay
- PSO Cache
- Descriptor Cache
- Parallel Command Recording
- GPU Scene / MDI
- SceneDepth 提交复用
- Swapchain 与 Present 流程
毛发计算、清理和合成应集中调度，减少额外的 RenderPass 中断和 GPU Barrier。
4. 禁止每帧 GPU → CPU 同步回读
毛发位置、引导发丝、跟随发丝以及透明链表都保留在 GPU。
Compute Shader
      ↓
     SSBO
      ↓
Vertex Shader
      ↓
Fragment Shader
      ↓
HairResolve
CPU 主要负责更新角色姿态、模拟参数和调度。
六、建议的性能验收标准
开发前冻结当前版本进行 A/B 对照。
测试场景	验证目标
原版 TestScene6	建立性能基线
集成 Hair 后，功能关闭	验证原有性能
Hair 开启，场景无毛发	验证空载成本
一个 Hair Cards 角色	验证发片开销
一个 GPU 模拟角色	单独测模拟开销
一个完整 Strand Hair 角色	测渲染和合成开销
多角色场景	验证 LOD 与预算
按照之前路线图的 P0 Windows 性能基线，分别记录 CPU 提交、GPU 渲染、Present 等待、帧时间中位数、P95、P99，以及绘制复用命中次数。

建议将关闭 Hair 时，原有场景多轮实测性能回退不超过 1%，绘制复用命中次数保持一致作为目标。1% 是建议验收指标，尚未实测。
七、最终建议
后续正式开发时，我建议明确以下优先级：
1. VulkanDrv 零修改。
2. OpenGLDrv 零修改。
3. 使用独立 jme3-hair 模块。
4. 尽量复用现有 RGI、FrameGraph、Material、Compute Shader 和 SSBO。
5. 优先采用全 SSBO 的 PPLL 方案。
6. 若遇到现有接口确实无法表达的功能，再单独评估最小化的通用后端扩展，独立进行性能回归。
以目前的源码来看，Hair Cards、GPU 毛发模拟，甚至完整的 Strand Hair 渲染，都有较大希望在不修改 VulkanDrv 的情况下完成。 最大的不确定性集中在高质量透明合成、抗锯齿和复杂毛发阴影。

本次仅做了源码分析，没有修改代码。

1 条注释
是的，应该独立一套hair shader和j3md资源
1 条注释
没错，设计上合理
那就确定后续 Hair 系统的设计原则。
- 统一 Groom 资产体系，管理引导发丝、渲染发丝、发片、发根绑定、物理参数和 LOD。TressFX 作为 GPU 物理模拟实现和发丝渲染参考。注释 1
- 独立 Hair Shader 和 J3MD 资源，毛发专用 SSBO、材质参数及 Shader 变体全部由 Hair 模块管理。注释 1
- 独立 jme3-hair 模块，通过公共 RGI 和 FrameGraph 接口接入。
- VulkanDrv、OpenGLDrv 零修改优先，保护现有绘制复用和缓存优化。
- 按需调度 Hair Pass，支持 Hair Cards、Strand Hair、简化 Mesh 的 LOD 切换。
- 与动画、物理、IK 系统协同，共享最终骨骼姿态和碰撞体。
- SDK 可视化编辑，支持创建、导入、绑定、模拟预览和参数配置。
后续开发顺序建议为 Groom 基础架构 → Hair Cards → GPU 物理模拟 → Strand Hair → 高级透明合成与阴影。

目前仅确定设计方向，尚未开始实现。

1 条注释
是的，重点是“vulkanDrv零修改，openglDrv零修改"，然后哪些可能需要评估的“
ShortCut 透明合成	需要进一步评估“可以先不实现；按照刚刚的讨论，你规划下开发内容分哪些阶段
我建议将整个 Hair 系统分为 8 个开发阶段，逐步做到接近 TressFX 的完整发丝模拟和渲染效果，同时把现有渲染后端的性能保护放在最高优先级。
一、确定开发约束
以下作为本次 Hair 系统的硬性设计约束。注释 1
约束	要求
VulkanDrv	零修改
OpenGLDrv	零修改
RGI	复用现有公共接口
FrameGraph	按需增加 Hair Pass
jme3-core	尽量减少修改，仅考虑必要的通用扩展
普通 PBRLighting、Lighting	保持独立，毛发使用专属材质
GPU Scene	保护现有提交和复用机制
Hair 模块	独立 jme3-hair
透明合成	优先采用全 SSBO 的 PPLL
ShortCut	暂缓
物理模拟	GPU Compute Shader
SDK	独立毛发编辑和预览功能
默认状态	未使用毛发时不分配专用 GPU 资源
如果某项高级功能必须扩展驱动才能实现，先将该功能列入待评估清单，继续完成其他阶段。
二、整体开发阶段
阶段	开发内容	优先级	工作量
P0	冻结性能基线、验证 RGI 能力	最高	小
P1	Groom 资产体系与模块架构	最高	中
P2	写实 Hair Cards 渲染	最高	中
P3	TressFX GPU 物理模拟	高	大
P4	Strand Hair 逐根发丝渲染	高	大
P5	PPLL、阴影、时序稳定性	高	大
P6	LOD、多角色与性能优化	高	中到大
P7	SDK 可视化制作与编辑器	高	大
每个阶段都提供可运行示例和验证入口，避免所有功能完成后才开始检查兼容性。
P0：性能基线与底层能力验证
这个阶段最重要，主要保护之前 VulkanDrv 的优化成果。
1. 冻结当前引擎版本
使用现有场景进行性能记录。
- 空场景。
- TestScene2。
- TestScene5。
- TestScene6。
- Sponza。
- GPU Scene 开启和关闭。
- VT 开启和关闭。
- Forward、Deferred、TiledDeferredCPU、TiledDeferredGPU。
2. 独立验证 Hair 所需的 GPU 能力
验证项目	目的
Compute → SSBO → Vertex Shader	验证发丝模拟驱动绘制
Fragment Shader 原子写入	验证 PPLL 节点生成
SSBO atomicExchange	验证链表头交换
SSBO atomicAdd	验证节点分配
Graphics → Graphics Barrier	验证绘制与合成同步
GPU Buffer 生命周期	验证切换场景及资源释放
多视口共享模拟结果	避免重复模拟
重点是在这个阶段提前确认全 SSBO PPLL 的可行性。
验收要求
- VulkanDrv、OpenGLDrv 零修改。
- OpenGL 和 Vulkan 均完成基础功能验证。
- 按 Windows P0 基线分别记录 CPU 提交、GPU 渲染和 Present 耗时。
- 建立后续性能回归对照数据。
P1：独立 Groom 资产体系
新建模块：
jme3-hair
├── asset
├── binding
├── control
├── simulation
├── rendering
├── framegraph
├── collision
└── debug
核心类规划
类名	职责
HairGroom	可复用毛发资产
HairGroup	刘海、马尾、侧发等分组
HairStrandData	发丝曲线数据
HairGuideData	引导发丝
HairBinding	毛发与头皮绑定
HairControl	角色毛发实例
HairAppState	毛发系统管理
HairLod	多级几何表示
HairSimulationSettings	物理参数
HairRenderSettings	渲染参数
TfxLoader	TressFX 资产导入
资产支持
- TressFX .tfx
- TressFX .tfxbone
- JME 原生 .j3o 毛发资产
- FBX、glTF 导入后的普通发片网格
- 材质 .j3m
Alembic Groom 导入可以留到后续扩展。
使用方式设想
以下是规划中的 API：
// 第一步：启用毛发系统
HairAppState hairState = new HairAppState();
stateManager.attach(hairState);

// 第二步：加载毛发资产
HairGroom groom = assetManager.loadAsset(
        new AssetKey<HairGroom>("Hair/Ponytail.j3o"));

// 第三步：添加到角色
HairControl hair = new HairControl(groom);
character.addControl(hair);

// 第四步：选择渲染与模拟模式
hair.setRenderMode(HairRenderMode.Cards);
hair.setSimulationEnabled(true);
验收要求
- 多角色共享同一个 Groom 资产。
- 每个角色拥有独立模拟状态。
- J3O 保存、重新加载、克隆正确。
- 正确处理角色删除、切场景及资源释放。
P2：写实 Hair Cards 渲染
这是最先能够用于实际游戏的阶段。
独立材质资源
Common/
├── MatDefs/
│   └── Hair/
│       ├── HairCards.j3md
│       ├── HairCards.vert
│       ├── HairCards.frag
│       ├── HairCardsShadow.vert
│       ├── HairCardsShadow.frag
│       └── HairCardsVelocity.vert
│
└── ShaderLib/
    └── Hair/
        ├── HairLighting.glsllib
        ├── HairShading.glsllib
        ├── HairCommon.glsllib
        └── HairDeformation.glsllib
材质功能
- 各向异性高光。
- 双层高光。
- 发丝方向控制。
- 发根到发梢颜色渐变。
- 逆光透射。
- 自遮蔽近似。
- Alpha Test。
- 双面着色。
- 法线贴图。
- Flow Map。
- 发丝粗糙度。
- 环境光与间接光。
- 骨骼动画。
- 阴影。
- 运动矢量。
渲染路径
第一版优先使用 Forward 毛发材质。

在 Deferred 视口下，通过已有 Forward fallback 绘制 Hair Cards，减少对 GBuffer 和 Deferred Lighting 的侵入。

后续再根据实际性能决定是否增加独立 Hair ShadingModel。
验收要求
在这个阶段，即使尚未接入 TressFX，也能够正常使用写实发片制作人物头发、胡须、眉毛。
P3：TressFX GPU 物理模拟
这是之前讨论的核心功能。

主要参考你的 TressFX-OpenGL，将计算逻辑移植到 JME 的 Compute Shader 和 SSBO 体系。
模拟功能
功能	计划
重力	实现
惯性	实现
阻尼	实现
风力	实现
发根固定	实现
长度约束	实现
局部形状约束	实现
全局形状约束	实现
胶囊碰撞	实现
跟随发丝插值	实现
SDF 碰撞	后续
发丝自碰撞	后续
湿发、结团	后续
Compute Shader 规划
HairSimulation/
├── UpdateRoots.comp
├── Integrate.comp
├── GlobalShapeConstraint.comp
├── LocalShapeConstraint.comp
├── LengthConstraint.comp
├── CapsuleCollision.comp
├── UpdateTangents.comp
├── UpdateFollowHair.comp
└── DeformCards.comp
这些是逻辑阶段。实际开发时根据数据依赖和性能决定哪些可以合并为一次 Dispatch。
与现有动画、IK 系统结合
```mermaid
flowchart TD
    A[AnimComposer] --> B[动画混合]
    B --> C[IK 求解]
    C --> D[最终骨骼姿态]
    D --> E[更新发根]
    D --> F[更新胶囊碰撞体]
    E --> G[HairSimulation]
    F --> G
    G --> H[Hair Cards 变形]
    G --> I[Strand Hair 插值]
```
关键要求
- 同一个角色每帧只模拟一次。
- 多视口共享模拟结果。
- GPU 模拟过程避免 CPU 回读。
- 支持固定时间步长和子步数。
- 支持暂停、恢复、单步、重置。
- 角色瞬移时重置模拟历史。
- 低帧率时限制模拟时间步长，避免发丝发散。
完成 P3 后，就已经拥有可以实际使用的动态头发系统。

即便暂时停止开发真实发丝，Hair Cards 也能够跟随人物运动、风力和碰撞产生动态效果。
P4：Strand Hair 真实发丝渲染
加入独立的逐根发丝渲染能力。
几何生成方式
优先使用 Vertex Shader 从 SSBO 读取发丝控制点，将每段曲线展开为面向摄像机的细条三角形。
发丝控制点

    ●
     \
      ●
       \
        ●

顶点着色器展开

   ●──●
    \  \
     ●──●
      \  \
       ●──●
这种实现可以复用现有三角形绘制能力，减少对特殊几何阶段的依赖。
Shader 规划
HairStrands.j3md
HairStrands.vert
HairStrands.frag
HairStrandLighting.glsllib
HairStrandExpansion.glsllib
HairCoverage.glsllib
着色功能
- 发丝切线高光。
- 发丝颜色。
- 发根和发梢粗细变化。
- 发丝宽度。
- 覆盖率计算。
- 透射和散射近似。
- 近距离发丝细节。
- 场景深度遮挡。
P4 可以先使用简化透明方式验证几何、绑定、光照和模拟数据的正确性，完整透明合成放在 P5。
P5：PPLL、毛发阴影与时序稳定性
这是整个系统技术风险最高的阶段。
1. 全 SSBO 透明合成
规划三个主要缓冲区：
HairHeadBuffer
HairNodeBuffer
HairCounterBuffer
对应三个 Pass：
HairClear
    ↓
HairRender
    ↓
HairResolve
需要实现：
- GPU 节点分配。
- 像素链表构建。
- 深度排序。
- 透明覆盖率。
- HDR 合成。
- 显存预算。
- 节点溢出检测。
- 超预算回退。
PPLL 显存成本需要特别注意。假设单节点压缩为 16 字节，按全屏平均预留 8 个节点计算：
分辨率	节点池显存
1280×720	112.5 MiB
1920×1080	253.1 MiB
2560×1440	450 MiB
3840×2160	1012.5 MiB
以上仅包含节点池，尚未计算链表头、计数器和其他资源。

因此需要支持按毛发屏幕覆盖区域限制资源规模，并检查设备 SSBO 大小上限。
2. 毛发阴影
按复杂程度逐步实现：
- Hair Cards 普通 Alpha Test 阴影。
- 低密度发丝阴影。
- 独立 HairShadow Pass。
- 根据 LOD 降低投影密度。
Deep Opacity Map 等高级阴影暂缓。
3. TAA 和 FSR
- 当前帧与上一帧发丝位置。
- 运动矢量。
- 覆盖率变化。
- 历史拒绝。
- Reactive Mask。
- LOD 切换时的历史重置。
与现有时序后处理结合，验证发梢闪烁、快速转头拖影和背景显露。
P6：LOD、多角色及性能优化
建议质量等级
等级	渲染方式	模拟方式
Low	简化发片或网格	骨骼驱动
Medium	Hair Cards	低频引导发丝模拟
High	Hair Cards / 低密度 Strands	GPU 模拟
Ultra	高密度 Strands	完整 GPU 模拟、PPLL
性能优化内容
- 根据屏幕覆盖率选择 LOD。
- 多角色共享静态资产。
- 降低远处模拟频率。
- 降低跟随发丝数量。
- 限制每帧模拟角色数量。
- 动态分配 PPLL 节点预算。
- 批量提交 Compute Dispatch。
- 复用 GPU Buffer。
- 全局毛发显存预算。
- 避免每帧 Java 对象和 DirectBuffer 分配。
- 加载阶段预热毛发 PSO。
Profiler 统计
Hair
├── Active Characters
├── Visible Characters
├── Guide Strands
├── Render Strands
├── Hair Cards
├── Simulation GPU Time
├── Shadow GPU Time
├── Render GPU Time
├── Resolve GPU Time
├── PPLL Memory
├── PPLL Overflow
└── Total GPU Memory
P7：SDK 毛发编辑器
SDK 功能可以在 P1 后逐步同步开发，P7 集中完善制作流程和验收。
1. Hair Groom Editor
独立毛发编辑器。
┌──────────────────────────────────────────────┐
│ Import  Generate  Bind  Play  Pause  Reset   │
├─────────────┬───────────────────┬────────────┤
│ Hair Groups │                   │ Inspector  │
│             │                   │            │
│ ☑ Bangs     │    3D Preview     │ Material   │
│ ☑ Ponytail  │                   │ Simulation │
│ ☑ SideHair  │                   │ Collision  │
│ ☑ Eyebrows  │                   │ LOD        │
│             │                   │            │
├─────────────┴───────────────────┴────────────┤
│ Strands    Guides    GPU Time    GPU Memory  │
└──────────────────────────────────────────────┘
2. SceneComposer
右键角色提供：
- Add Hair Groom
- Import TressFX
- Generate Hair From Scalp
- Generate Root Binding
- Edit Hair Collision
- Open Hair Editor
3. 可视化调试
- 显示发根和绑定三角形。
- 显示引导发丝。
- 显示跟随发丝。
- 显示头、颈、肩胶囊碰撞体。
- 编辑风力和物理参数。
- 手动锁定 LOD。
- 播放角色动画。
- 检查穿模。
- 保存和重新加载。
- 支持撤销与重做。
三、完整 FrameGraph 接入规划
```mermaid
flowchart TD
    A[Animation / IK] --> B[HairSimulation]
    B --> C[ManagedShadows]
    B --> D[HairShadow]
    C --> E[Opaque / GBuffer]
    D --> E
    E --> F[Lighting]
    F --> G[Sky / Fog]
    G --> H[HairClear]
    H --> I[HairRender]
    B --> I
    I --> J[HairResolve]
    J --> K[Transparent]
    K --> L[Velocity]
    L --> M[TAA / FSR]
    M --> N[Tonemap]
    N --> O[GUI / Present]

    style B fill:#247052,color:#fff
    style D fill:#247052,color:#fff
    style H fill:#247052,color:#fff
    style I fill:#247052,color:#fff
    style J fill:#247052,color:#fff
```
绿色部分为新增 Hair Pass。图中是预期的主要依赖关系，普通透明物体与毛发交叠、雾和 MSAA 的具体合成顺序需要在 P5 验证。

不同使用模式动态启用不同 Pass。
Pass	无毛发	静态发片	动态发片	完整发丝
HairSimulation	—	—	✓	✓
HairShadow	—	—	—	按需
HairClear	—	—	—	✓
HairRender	—	—	—	✓
HairResolve	—	—	—	✓
四、暂缓开发的功能
以下功能独立列为后续研究项，首版可以先不实现。
功能	原因
ShortCut OIT	需要进一步评估现有后端能力
Deep Opacity Maps	增加额外的阴影资源与合成成本
SDF 毛发碰撞	需要额外距离场资源
毛发自碰撞	计算成本较高
毛发湿润与结团	高级物理效果
Path Tracing Hair	超出当前渲染范围
Alembic 原生导入	涉及额外资产依赖
Mesh Shader 发丝绘制	可能需要扩展后端
Async Compute 毛发模拟	涉及现有 Vulkan 队列和同步设计
五、建议划分为三个可交付版本
版本	包含阶段	最终效果
V1.0	P0～P3	写实动态发片、GPU 物理、碰撞、骨骼和 IK 绑定、基础 SDK 编辑
V2.0	P4～P5	逐根真实发丝、PPLL、毛发阴影、时序稳定
V3.0	P6～P7	完整 Groom 编辑器、多角色、LOD、显存预算和性能优化
我建议优先完成 V1.0，再开发逐根发丝。 V1.0 已经能够服务实际角色制作，而且可以提前验证整个 Groom 架构、GPU 物理模拟、SDK 资产流程，以及对原有 Vulkan 性能的影响。

整个开发周期都将 VulkanDrv 零修改、OpenGLDrv 零修改作为约束。当前仅完成开发规划，尚未修改代码或文档。

如果场景中没有头发，那么frameGraph那些pass还会添加进去吗？还是说会添加进去但是会被frameGraph裁切掉？
用时 2m 13s
按照我们的设计，场景中没有毛发时，FrameGraph 根本不会添加任何 Hair Pass。 在构建帧图之前就判断是否存在毛发渲染需求，避免产生额外的 Pass 声明、依赖分析、拓扑编译和 GPU 资源分配开销。

我建议采用两级控制机制。
一、第一级：按需构建 FrameGraph
由 HairManager 管理已注册的毛发组件，根据实际需求动态添加 Pass。

示意代码：
if (hairManager != null && hairManager.hasActiveHair()) {
    if (hairManager.requiresSimulation()) {
        hairManager.appendSimulationPasses(graph);
    }
}
绘制阶段按视口判断：
if (hairManager != null && hairManager.hasVisibleStrands(viewPort)) {
    hairManager.appendHairClearPass(graph, viewPort);
    hairManager.appendHairRenderPass(graph, viewPort);
    hairManager.appendHairResolvePass(graph, viewPort);
}
通过组件注册、注销维护毛发集合，避免每帧遍历整个场景查找毛发对象。
不同场景下的实际 Pass 添加情况
场景	HairSimulation	HairShadow	HairClear	HairRender	HairResolve
没有毛发	❌	❌	❌	❌	❌
毛发系统关闭	❌	❌	❌	❌	❌
静态 Hair Cards	❌	❌	❌	❌	❌
动态 Hair Cards	✅	❌	❌	❌	❌
可见真实发丝	✅	按需	✅	✅	✅
真实发丝离开视野	按需	按需	❌	❌	❌
远距离退化为静态网格	❌	❌	❌	❌	❌
静态和动态 Hair Cards 的绘制及普通阴影走现有渲染流程，表中只统计新增的专用 Hair Pass。
二、第二级：FrameGraph 自动裁切
我刚检查了你现在的 FrameGraph 实现，已经提供了两种动态扩展方式。
接口	裁切行为
addExpansionPass()	默认保留内部添加的所有 Pass
addResourceExpansionPass()	支持根据资源依赖裁切无用 Pass
addPass()	支持正常的无用 Pass 裁切
.sideEffect()	显式保留执行
[FrameGraph.java (line 1163)](/D:/MyWorks/Jme3/Sources/jmonkeyengine/jme3-core/src/main/java/com/jme3/renderer/framegraph/FrameGraph.java:1163)

Hair 系统应优先使用资源依赖完整的声明方式，让 FrameGraph 有机会进一步裁切无用的中间计算。

例如：
HairClear
    ↓
HairRender
    ↓
HairResolve
    ↓
SceneColor
如果整个输出无人使用，且这些 Pass 只写临时资源、没有其他可观察副作用，FrameGraph 可以裁切整条依赖链。

但 HairSimulation 涉及跨帧物理状态更新，写入持久资源，不能简单根据当前帧是否绘制来裁切，需要由 HairManager 判断是否执行。
三、两种方案的性能区别
开销	按需添加 Pass	添加后自动裁切
Pass 对象创建	无	可能存在
资源声明	无	有
依赖分析	无新增	有
拓扑缓存键构建	无新增	有
FrameGraph 编译工作	无新增	可能存在
GPU 命令执行	无	成功裁切后无
临时 GPU 资源分配	无	成功裁切后无
持久资源占用	可避免	取决于资源管理
考虑到你之前对 Vulkan CPU 提交性能做的大量优化，应当优先选择按需添加，自动裁切作为补充。
四、没有毛发时的实际 FrameGraph
```mermaid
flowchart TD
    A[SceneQueue] --> B[ManagedShadows]
    B --> C[Opaque / GBuffer]
    C --> D[Lighting]
    D --> E[Sky / Fog]
    E --> F[Transparent]
    F --> G[PostProcessing]
    G --> H[Present]
```
有真实发丝时：
```mermaid
flowchart TD
    A[SceneQueue] --> HA[HairSimulation]
    HA --> B[ManagedShadows]
    HA --> HB[HairShadow]
    B --> C[Opaque / GBuffer]
    HB --> C
    C --> D[Lighting]
    D --> E[Sky / Fog]
    E --> HC[HairClear]
    HC --> HD[HairRender]
    HD --> HE[HairResolve]
    HE --> F[Transparent]
    F --> G[PostProcessing]
    G --> H[Present]

    style HA fill:#247052,color:#fff
    style HB fill:#247052,color:#fff
    style HC fill:#247052,color:#fff
    style HD fill:#247052,color:#fff
    style HE fill:#247052,color:#fff
```
五、建议作为正式验收条件
当原有游戏场景完全没有毛发时：
- 新增 Hair Pass 数量为 0。
- 新增 Hair 专用 GPU Buffer 数量为 0。
- 新增 Hair Shader 编译数量为 0。
- 新增 Hair PSO 数量为 0。
- 新增 Draw Call 和 Compute Dispatch 数量为 0。
- FrameGraph 原有拓扑保持一致。
- Vulkan 绘制复用命中次数保持一致。
- VulkanDrv、OpenGLDrv 零修改。
如果之前加载过毛发，随后删除最后一个毛发实例，还需要安全回收其专用资源。

最终目标是让没有使用 Hair 的项目，只承担极少量的启用状态判断开销。 实际性能通过现有场景的 A/B 测试验收。

用按需添加的方式
1 条注释
然后评估下8个阶段，让你推进大概需要多长时间
确定采用按需添加 Hair Pass 的方式，无毛发场景直接跳过相关帧图构建。

结合当前 jME3 已具备的 RGI、Vulkan、FrameGraph、Compute Shader、SSBO、动画和 IK 系统，以及你提供的 TressFX-OpenGL 源码，我对这八个阶段重新估算如下。注释 1
一、各阶段开发时间预估
以下按我直接编写代码、编译、运行验证和修复问题的有效工作时间估算。由于尚未实际启动移植，时间仅供安排开发顺序，实际耗时可能超出范围。
阶段	开发内容	预计耗时
P0	冻结性能基线、验证 RGI 能力	1–2 小时
P1	Groom 资产、模块架构、TFX 导入、序列化	2–4 小时
P2	写实 Hair Cards 材质、光照、阴影	3–5 小时
P3	TressFX GPU 模拟、碰撞、发根绑定、发片变形	5–9 小时
P4	Strand Hair 真实发丝绘制	3–6 小时
P5	PPLL、毛发阴影、TAA 和 FSR 兼容	6–12 小时
P6	LOD、多角色、资源预算与性能优化	4–8 小时
P7	SDK 毛发编辑器、可视化绑定、实时预览	6–12 小时
合计	完整功能初版	30–58 小时
另外建议预留 10–20 小时用于真实角色测试、画质调整、兼容性修复和性能回归。

整体可以按 40–78 小时规划。这是较乐观的工程估算，尚无实际移植速度数据支撑。
二、如果每天晚上开发 5 小时
时间	计划推进内容
第 1 晚	P0 + P1，基础架构与资产导入
第 2 晚	P2，写实 Hair Cards
第 3–4 晚	P3，GPU 物理模拟
第 5 晚	P4，真实发丝渲染
第 6–8 晚	P5，透明合成、阴影与时序处理
第 9–10 晚	P6，LOD 与多角色优化
第 11–13 晚	P7，SDK 可视化编辑器
第 14–16 晚	综合测试和性能回归
可以按 8–16 个晚上安排，具体以每个阶段的验收结果为准。
三、三个版本分别需要多久
版本	功能	累计预计耗时
V1.0	Groom + Hair Cards + GPU 物理模拟	11–20 小时
V2.0	增加真实发丝、PPLL、阴影与时序处理	20–38 小时
V3.0	增加完整 LOD、多角色优化、SDK 编辑器	30–58 小时
综合验收	真实资产、画质、兼容性及性能回归	40–78 小时
四、最难预估的三个阶段
P3：物理模拟
TressFX-OpenGL 已经有计算着色器作为参考，主要时间会花在：
- JME 骨骼坐标系与发根绑定。
- 角色缩放和旋转。
- 胶囊碰撞及穿模。
- 引导发丝与发片顶点的映射。
- 不同帧率下的模拟稳定性。
P5：透明合成
这是最容易超出预估的阶段。
- 全 SSBO PPLL 的双后端验证。
- 高分辨率下的显存控制。
- 多层透明排序。
- 毛发与其他透明物体交叠。
- TAA 拖影、发丝闪烁。
- Vulkan GPU 同步与资源生命周期。
如果遇到必须修改 VulkanDrv 或 OpenGLDrv 才能解决的问题，按之前约定暂缓对应高级功能。
P7：SDK 编辑器
导入、参数修改和预览相对容易。真正费时间的是视口交互，包括发根绑定可视化、碰撞体手柄、引导线编辑、撤销重做以及保存重载。

SDK 完整构建仍由你负责，我可以进行独立编译和隔离验证。
五、我的建议
第一轮先安排 P0～P2，约 6–11 小时，优先获得可见效果，并验证架构和双后端兼容性。

随后集中完成 P3，这时就可以拿实际角色测试动态马尾、刘海、长发摆动了。

整个开发过程中坚持以下约束：
- VulkanDrv 零修改。
- OpenGLDrv 零修改。
- Hair Shader、J3MD 完全独立。
- FrameGraph 按需添加 Pass。
- 无毛发场景保持原有渲染拓扑。
- ShortCut 暂缓。
- 每阶段独立验证，保护已有性能优化。
目前仅进行时间评估，尚未开始开发。