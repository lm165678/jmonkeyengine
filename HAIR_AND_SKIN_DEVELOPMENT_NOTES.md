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
