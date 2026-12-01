# RGI 显式绘制接口与旧资产兼容

本轮在已有 OpenGL 后端收口之上，继续迁移实际场景的绘制提交。
这与先前仅验证独立资源示例的状态不同：普通 Material / Geometry 绘制现在经
`RGIMeshSubmission` 展开 Mesh、LOD、Hybrid 和实例参数，再进入
`RGICommandContext`。公共 Draw 接口不接收 Mesh 或 Geometry。

## 调用边界

```text
Scene / Geometry / Mesh / Material / J3MD / J3M
                   |
             Renderer 兼容适配
   prepareRenderState / prepareShader / renderMesh
                   |
      RGIGraphicsPipeline + RGIShaderBindings
             + RGIVertexInput
                   |
           RGICommandContext
          Draw / DrawIndexed / Dispatch
                   |
       OpenGLDrv                VulkanDrv
    PendingState/SetupDraw     VkPipeline/描述符/命令缓冲
```

`RGIInterface` 是中立资源创建和命令上下文入口。旧 Renderer 的资源上传、清理、
原生互操作兼容方法移到 `RGILegacyBackend`，jME 资源导入位于 `RGILegacyBridge`。
新的后端不需要为了实现公共 RGI 而提供一套假装可用的 `renderMesh`。
目前 Vulkan 支持下述显式资源示例，**尚不支持把完整旧场景直接交给 VulkanRenderer**。

资源创建与绘制分离：program 保存 shader 阶段，pipeline 保存固定状态、顶点布局和
附件兼容描述；具体纹理、参数与顶点/索引缓冲由 bindings/input 指定。
描述中的公共类型没有 GL/Vulkan 原生句柄。后端对象不能序列化到 J3O/J3M，
也不能跨设备或跨所属渲染线程使用。

OpenGL 的 `PendingState` 表示接下来要使用的内容，原 `RenderContext` 表示已经提交
给驱动的状态。Draw/Dispatch 消费前者并使用后者避免冗余 GL 调用。
资源上传、清屏、读回、互操作状态恢复与绘制有各自的执行边界。
第一版仍使用已有渲染线程，不增加独立 RGI 线程或逐 Draw 命令对象。

## 绘制一个 Geometry 的实际调用链（2026-12-01）

以下以普通、有索引、不启用 GPU Scene 合批的 Geometry 为例，按当前源码描述。
Geometry 仍持有 Mesh、Material、变换和灯光信息，应用只需 attachChild。
一次 Geometry 可能因阴影、深度、GBuffer、灯光分批等原因产生多次 Draw。
FrameGraph 调度 Pass 和资源依赖，不是每个 Geometry 都创建一个 Pass。

```mermaid
flowchart TD
    A[应用创建 Geometry / Mesh / Material] --> B[挂入 Scene / ViewPort]
    B --> C[RenderManager 遍历场景、视锥剔除、加入 RenderQueue]
    C --> D[视口 FrameGraph / 渲染路径调度 Pass]
    D --> E[Pass 消费 Geometry 队列]
    E --> F[RenderManager.renderGeometry]
    F --> G[设置世界矩阵、选择普通或强制 Material / Technique]
    G --> H[Material.render]
    H --> I[合并 RenderState / 选择 shader 变体 / 更新参数与资源]
    I --> J[Technique.render / TechniqueDefLogic.render]
    J --> K[prepareShader / renderMeshFromGeometry]
    K --> L[Renderer.renderMesh / RGIRenderer]
    L --> M[RGIMeshSubmission.draw]
    M --> N[RGILegacyBridge 导入或复用资源和状态缓存]
    N --> O[RGICommandContext 绑定 Pipeline / ShaderBindings / VertexInput]
    O --> P[RGIDrawIndexedPrimitive]
    P --> Q[OpenGLDrv PendingState]
    Q --> R[setupDraw / setupIndexBuffer]
    R --> S[应用状态差异、更新 shader 参数、绑定顶点与索引]
    S --> T[GL / GLExt 绘制调用]
    T --> U[LWJGL 或平台绑定 → OpenGL 驱动 → GPU]
```

逐层职责与实际入口：

1. **收集与调度。** `RenderManager.renderScene` 遍历场景并将可见 Geometry 加入
   ViewPort 的 RenderQueue；视口 FrameGraph 调度阴影、主场景和后处理等工作。
   传统队列入口为 `renderViewPortQueues`，实际消费方式取决于所选渲染路径。
2. **场景对象转为材质绘制。** `RenderManager.renderGeometry(Geometry, LightList)`
   设置世界矩阵，处理 forcedTechnique / forcedMaterial，进入 `Material.render`。
   世界矩阵随后经 uniform binding 提供给 shader，不是直接变成一个 GL 矩阵调用。
3. **准备材质。** `Material.updateRenderState` 合并有效状态并调用
   `prepareRenderState`；`Technique.makeCurrent` 选择 defines 对应的 shader，
   Material 更新矩阵等全局参数、材质参数、覆盖参数和环境光参数。
   J3MD 决定 Technique / shader 声明，J3M 提供实例参数。
4. **执行 Technique。** `Technique.render` 转交 TechniqueDefLogic；例如
   `SinglePassAndImageBasedLightingLogic.render` 填充本批灯光参数，然后
   `prepareShader`，再调用 `DefaultTechniqueDefLogic.renderMeshFromGeometry`。
   后者提取 Mesh、LOD 和实例数据，调用 `Renderer.renderMesh`。
5. **Renderer 兼容适配。** 现有 `GLRenderer` 继承 `RGIRenderer`；该入口进入
   `RGIMeshSubmission.draw`，解析 LOD 索引、拓扑、实例数和 Hybrid 分段并记录统计。
   Mesh 的解释在这一层完成，公共 Draw 不接收 Geometry / Mesh。
6. **建立 RGI 待提交状态。** `RGILegacyBridge` 将旧 shader、RenderState、顶点数据、
   索引和目标导入或复用为 RGI 对象。调用
   `RGISetGraphicsPipeline`、`RGISetShaderBindings`、`RGISetVertexInput`，
   然后发出带 firstIndex / indexCount / baseVertex / instanceCount 等参数的
   `RGIDrawIndexedPrimitive`。无索引 Mesh 使用 `RGIDrawPrimitive`。
7. **OpenGL 实现。** 当前 OpenGLDrv 自身实现 RGICommandContext。
   绑定命令更新 PendingState，Draw 调用 `setupDraw` 与 `setupIndexBuffer`。
   setupDraw 消费固定状态、shader/参数和顶点输入；RenderContext 缓存已生效状态，
   避免重复提交。需要更新的顶点/索引数据在对应资源更新入口上传。
8. **实际执行。** 常规单实例索引绘制进入 `glDrawRangeElements`，实例绘制进入
   `glDrawElementsInstancedARB`，无索引绘制使用 `glDrawArrays` 或实例版本。
   特殊 baseVertex / firstInstance 及 GPU Scene 使用对应 indirect 路径。
   GL/GLExt 经 LWJGL 或平台绑定调用驱动。Draw 返回表示命令已提交，不能据此认为
   GPU 已完成；读回、同步与最终窗口呈现各有生命周期。

### Forward 与 Deferred 的区别

```mermaid
flowchart TD
    A[可见 Geometry] --> B{渲染路径}
    B -->|Forward| C[主颜色 Pass / 普通材质 Technique]
    C --> D[该 Geometry shader 求值材质与灯光，写颜色]
    B -->|Deferred / TiledDeferred| E[GBufferPass / GBuffer Technique]
    E --> F[该 Geometry shader 写表面属性与深度]
    F --> G[后续 Lighting / Probe GI 等 Pass]
    G --> H[读取 GBuffer，按路径求值光照并合成颜色]
    D --> I[后处理 / 最终输出]
    H --> I
```

GBufferPass 选择 `GBuffer` Technique，再调用同一个 `RenderManager.renderGeometry`。
因此 GBuffer 中物体的绘制仍走上面的 Material → Renderer → RGI 链；后面的光照
Pass 是另外的工作，不等于再绘制一遍原物体的普通 Forward 材质。
不满足延迟路径条件的物体按既有规则走 Forward；透明和特殊队列仍由路径安排。
阴影 Pass 也可复用相同提交链，但选择阴影所需的 Technique 和输出目标。
GPU Scene 会改变收集/合批/剔除和提交方式，最终使用 indirect RGI Draw，
不能将上述普通 Geometry 链理解成每个可见物体都必然单独提交一个 Draw。

### 当前兼容边界

`prepareRenderState` / `prepareShader` 延迟到 Draw/Dispatch 消费。
旧 Material 的部分纹理、image、UBO/SSBO 绑定仍经过 Renderer / RGILegacyBackend
兼容入口执行；不能将当前主路径描述成全部资源都已进入一个不可变 Bindings 对象。
公共显式资源示例有独立的完整描述，但其支持范围小于现有 OpenGL 材质系统。
后端内部 setupDraw 使用已有立即应用方法是实现细节，上层新绘制使用准备/提交入口。

当前完整旧场景沿这条链运行在 OpenGLDrv；VulkanDrv 仅验证了公共显式离屏子集，
尚未接通完整旧 Material / FrameGraph / 窗口路径。
以上流程沿现有渲染线程执行，PendingState 不代表另开 RGI 线程或跨线程命令队列。

源码定位：`RenderManager.renderScene/renderGeometry`、`Material.render/updateRenderState`、
`Technique.render`、`DefaultTechniqueDefLogic.renderMeshFromGeometry`、
`SinglePassAndImageBasedLightingLogic.render`、`RGIRenderer.renderMesh`、
`RGIMeshSubmission.draw/bind`、`OpenGLDrv.setupDraw/RGIDrawIndexedPrimitive`、
`GBufferPass.execute`。这些方法名可直接在当前源码检索，避免行号随迁移失效。

## 普通应用不需要重写 Geometry

```java
// 第一步：照常创建 Mesh 和 Geometry。
Geometry geometry = new Geometry("Box", new Box(1, 1, 1));
// 第二步：继续使用原来的 J3MD 或加载已经保存的 J3M。
Material material = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
material.setColor("BaseColor", ColorRGBA.White);
material.setFloat("Metallic", 0.5f);
material.setFloat("Roughness", 0.7f);
geometry.setMaterial(material);
// 第三步：场景、RenderManager 和渲染路径仍负责提交。
rootNode.attachChild(geometry);
```

现有 J3MD 的 Technique、defines 和 shader 声明、J3M 参数、Mesh 顶点数据、Geometry
变换及 Scene 图保持原来的应用接口。后处理和 FrameGraph 也保留上层使用方式。
不要在每个应用/Pass 中重复解包 Mesh；适配器集中处理 LOD、实例、Hybrid、
GPU Scene indirect/multidraw/compacted draw 和统计。

## 从立即设置方法迁移

`Renderer.applyRenderState`、`Renderer.setShader` 及相应 GLRenderer 入口保留立即
生效的兼容语义，并使用 Java `@Deprecated` 和 Javadoc 指明替代入口。
普通绘制改用 `prepareRenderState` / `prepareShader`，状态和参数在接下来的
Draw/Dispatch 被消费。调用方必须保持描述及参数有效，不能在消费前并发修改。

```java
// 第一步：准备这一批绘制的固定状态。
renderer.prepareRenderState(renderState);
// 第二步：准备 shader 与该批次参数，普通材质无需手动做这些工作。
renderer.prepareShader(shader);
// 第三步：适配器生成/复用 RGI 管线和资源绑定，提交绘制范围。
renderer.renderMesh(mesh, lod, instances, instanceData);
```

材质及各 lighting technique、Deferred passes、阴影复制和计算光剔除已迁移。
Material 的 shader 预加载仍有立即编译需求，不能直接替换成不会消费的 prepare。
`invalidateState` 保留原来立即恢复 native 默认状态的保证，且清除适配器待提交状态。
新增的低层扩展应直接使用中立描述与 `RGICommandContext`。

## 同一份 GLSL 的 OpenGL / Vulkan 示例

入口 `jme3test.renderer.TestRGIResources` 使用同一份 Resource.vert / Resource.frag：

1. 创建 `RGIShaderProgram`。
2. 创建包含布局、拓扑及固定状态的 `RGIGraphicsPipeline`。
3. 创建顶点/索引缓冲、采样纹理、参数绑定及 `RGIVertexInput`。
4. 声明目标用途并开始 Pass。
5. 在 `RGICommandContext` 绑定 pipeline/bindings/input，调用 indexed draw。
6. 结束 Pass，转换到读回用途，读回后按设备所有权释放资源。

OpenGL 使用 GLSL；Vulkan 在 program/pipeline 创建阶段通过官方 LWJGL shaderc
编译为 SPIR-V。共享前导处理实例编号、采样器绑定和 clip-Z 差异。
编译不在 Draw 热路径上执行。旧 J3MD 的 OpenGL shader 源码处理保持原路径，
不向全部旧材质自动插入 Vulkan 宏。具体使用、控件和自动验证命令见示例 Javadoc。

这不等于所有旧 GLSL 已经可直接在 Vulkan 上编译。旧式非 block uniform、各 GLSL
版本、ShaderNode、geometry/tessellation、绑定布局和 shader 特性仍需逐项适配。
未来 DX12 也需要从统一源语言到其 shader 格式的编译链，当前没有实现 DX12 后端。

## 后续 Vulkan RGI 实施注意事项（2026-12-01）

提醒约定：以后继续 Vulkan RGI / VulkanDrv 或讨论后端接入时，先向用户说明本节
尚未完成的项目与当前验证边界，再确定该批实施范围。本节是后续开发约束和待办，
不表示已实现完整 Vulkan 后端，也不是定时提醒。

当前公共绘制接口已偏向 Vulkan / DX12 的显式模型，具备继续实施 VulkanDrv 的基础：

- 资源创建与绘制分离，先创建资源，再绑定和 Draw / Dispatch。
- Pipeline 描述 shader、顶点布局、拓扑、固定状态与附件兼容要求。
- Bindings 和 VertexInput 独立绑定，公共 Draw 不接收 Geometry / Mesh。
- OpenGLDrv 通过 PendingState 和已生效状态缓存适配上述语义。
- 同一公共接口和同一份 GLSL 的 OpenGL / Vulkan 离屏输出已验证一致；
  验证范围限于显式资源子集，不能推断完整旧 J3MD 或所有 GLSL 已可在 Vulkan 运行。

后续实施前逐项核对：

1. **公共契约与兼容层。** 保持 Geometry / Mesh / Scene、J3MD / J3M、后处理与
   FrameGraph 上层用法。继续收敛 Texture / Sampler / Image / UBO / SSBO 绑定，
   避免让 VulkanDrv 被迫模拟所有 OpenGL 全局状态。必要的后端差异通过明确能力
   与回退表达，不把原生句柄、GL/Vulkan 常量放进公共 API。
2. **绑定与 shader 布局。** 明确 descriptor set / binding、uniform block 布局、
   数组、采样器与 storage resource 的契约，以及绑定缓存失效和有效期。
   GLSL 继续作为源语言，Vulkan 创建阶段生成 SPIR-V；适配原有 loose uniform、
   ShaderNode、defines、各 shader stage。编译和布局创建不进入每 Draw 热路径。
3. **Pipeline 缓存。** 区分固定状态与动态状态，覆盖顶点布局、附件格式、MSAA、
   深度、混合等兼容条件。正确构造缓存键并管理生命周期，避免每帧创建 Pipeline，
   也不能只凭 shader 相同就复用不兼容管线。
4. **FrameGraph 同步。** 逐资源/子资源记录用途、读写访问与布局，表达 stage/access
   依赖；多队列接入时再处理 ownership 和跨队列同步。当前 whole-resource
   shader-write publication 不是完整 Vulkan 图像布局或队列同步方案。
5. **提交与资源寿命。** 首版沿用现有渲染线程；定义上传数据、描述符、命令缓冲
   在提交前后由谁持有、何时可重用。资源回收必须考虑 GPU 完成状态，覆盖
   frames in flight、失败清理、resize 和关闭。避免逐 Draw 临时对象、冗余上传与
   为简化实现而每帧等待整个设备空闲。
6. **坐标与输出。** 核对 clip-Z、Y/viewport、front-face、纹理与读回朝向、深度
   及 reversed-Z 契约，保持材质光照与线性/sRGB/HDR 输出一致。后端转换统一处理，
   不在每份应用 shader 中各自修补。
7. **呈现与 SDK。** 离屏成功后，单独验收交换链、resize、最小化、重建、SDR/HDR
   和 SDK AWT 嵌入。遵守 SDK 由用户构建的约定；引擎诊断不等于 SDK 产品验收。
   同时核对 shader 编译器等原生依赖的支持平台、许可证、校验和与分发完整性。
8. **逐阶段验收。** 先扩展共享示例的资源/布局/偏移/同步负例，再覆盖旧材质、
   Forward、Deferred、TiledDeferredCPU/GPU、GPU Scene、阴影、GI 与后处理。
   每批修改都回归 OpenGL；旧新画面要求一致，同机帧率容差不超过用户要求的
   5 FPS，保留原始数据。跨 API 对照遇到浮点差异须量化并说明，不能直接宣称
   逐字节相同，也不能通过降低质量来满足性能目标。
9. **性能测量。** 按路线图 P0 固定 GPU、分辨率、相机、曝光、输出模式和限帧，
   预热后交错比较；分别记录应用/CPU 提交、GPU、帧外等待与呈现、P95 和显存。
   当前 OpenGL 对照通过不代表 Vulkan 性能已经通过，也不构成其他硬件的保证。

## 验证与范围

`RGIExplicitMainPathTest` 在模拟 native draw 消费点比较新旧状态/资源/范围，并禁止
主适配器退回 `RGIRenderMesh*`。`RGIArchitectureTest` 检查公共资源描述和命令接口
不暴露场景对象或 OpenGL 类型。既有生命周期、FrameGraph、GPU Scene 测试保留。

`rgiRendererParitySmoke` 检查实际 OpenGL 四路径、resize 和切回后的恢复。
`rgiOpenGLResourceSmoke` / `rgiVulkanResourceSmoke` 比较同一 GLSL 的实际输出，
覆盖非零 VB/IB 偏移、firstIndex、baseVertex、firstInstance、目标重建、读回和异常恢复。

旧版/当前版的完整场景像素与性能使用 `tools/verify-rgi-parity.ps1` 交错 ABBA；
`tools/rgi/summarize-rgi-parity.ps1` 检查矩阵完整性、逐字节输出和 FPS 差值。
示例源码编译通过不代表所有需要外部资产、输入、网络或平台特性的交互示例都已实机验收。

FrameGraph 目前仍使用既有 whole-resource shader-write publication。
完整 Vulkan/后续 DX12 还需要逐资源/子资源访问与布局、队列同步、完整材质绑定、
窗口交换链和 SDK 嵌入。这些未实现项不能用最小三角形或 OpenGL 的性能对照替代验收。
本轮不构建、打包、安装或启动 SDK。

## 本轮实测记录（2026-11-30 / 12-01）

引擎基线 `fd0e1c268fe2f5de4117ab9581b493bb15fd3ede`，候选为本轮工作区。
Windows x64、RTX 5060 Ti、NVIDIA 576.88、SDL/OpenGL 4.5、JDK 25 编译到 Java 11。
与任务无关的 HorizonAO 和 KTX 工作区修改同时覆盖基线、候选，避免混入对照。
用户 TestGame 资产只读，SDK 源码/产品不变。

2560×1440 全屏，VSync 和限帧关闭；每个配置按旧/新/新/旧运行，
每次预热 1000 帧、测量 1200 帧。FPS 为两次 run 的帧时间中位数平均值的倒数。
以下八组在各自渲染路径内，四次运行的全图 RGBA **逐字节一致**：

| 场景 | 路径 | 旧 FPS | 新 FPS | 差值 |
| --- | --- | ---: | ---: | ---: |
| TestScene2 | Forward | 376.60 | 373.21 | −3.39 |
| TestScene2 | Deferred | 313.77 | 311.85 | −1.92 |
| TestScene2 | TiledDeferredCPU | 304.38 | 303.54 | −0.84 |
| TestScene2 | TiledDeferredGPU | 308.15 | 307.34 | −0.81 |
| TestScene8 | Forward | 225.17 | 223.98 | −1.19 |
| TestScene8 | Deferred | 241.75 | 241.83 | +0.08 |
| TestScene8 | TiledDeferredCPU | 237.31 | 238.06 | +0.76 |
| TestScene8 | TiledDeferredGPU | 239.86 | 239.01 | −0.85 |

满足这台机器和这些场景的 ±5 FPS 标准，不能据此承诺其他硬件或全部示例恒等。
Deferred 系列仍为 Scene2 70/0、Scene8 66/0 个 deferred/forward geometry。
没有靠回退 Forward、降低画质或改变 shader 算法取得结果。

| 场景／路径 | 旧→新整帧 P95 ms | 旧→新 GPU 中位 ms | 旧→新应用提交中位 ms |
| --- | --- | --- | --- |
| Scene2 / Forward | 2.9802→2.9842 | 2.437936→2.438272 | 0.84905→0.87305 |
| Scene2 / Deferred | 3.5494→3.6188 | 2.956256→2.954480 | 3.15050→3.16655 |
| Scene2 / TiledCPU | 3.7371→3.7299 | 3.042560→3.038336 | 3.24700→3.25385 |
| Scene2 / TiledGPU | 3.6585→3.6429 | 2.997936→2.999600 | 3.20840→3.21410 |
| Scene8 / Forward | 4.8023→4.7571 | 4.198816→4.203008 | 1.01550→1.03195 |
| Scene8 / Deferred | 4.5506→4.5512 | 3.879824→3.882464 | 4.09785→4.09765 |
| Scene8 / TiledCPU | 4.6831→4.6845 | 3.967856→3.964896 | 4.17500→4.16145 |
| Scene8 / TiledGPU | 4.6249→4.6532 | 3.926864→3.933936 | 4.12845→4.14480 |

应用提交使用墙钟，包含驱动等待，不等同于纯 Java CPU 计算量；GPU query 不包含
回调后的呈现。帧外间隔另有记录，不将它全部解释为 swap。遵循路线图 P0，
不声称 CPU 零开销或把小幅波动解释为优化收益。

原始证据在 `build/rgi-explicit-fullscreen`，可检查
`checked-summary/{paired-summary,per-run-summary}.csv` 和 `validation.txt`。
`tools/rgi/summarize-rgi-parity.ps1` 检查八组矩阵、全部四次输出及 FPS 容差。

主路径、架构、公共资源新增回归共 41 项最终通过，含任意 GLSL uniform 名、
实际声明与非零 firstInstance 上传匹配、编译/链接失败回收、close 后旧句柄失效、
invalidate 后计算禁止沿用 native 残留绑定、布局/附件/缓冲区范围拒绝。
最终公共资源检查不改变旧 Material 的 GLSL 源码；legacy bridge 缓存命中不分配
逐 draw 对象，public 描述扫描不进入 legacy 路径。

最终定向 OpenGL / FrameGraph / GPU Scene / NativeObject disposal 合计 **527 项**
通过（包含上述 41 项，零失败/跳过）；全部 jme3-examples 源码编译通过。
最终原生回归开启 Java assertions，四路径/resize/恢复、OpenGL 及 Vulkan 资源
smoke 均通过。两后端 SHA-256 相同：128×96 为
`ddd671222c313aa23a149f518bcee85ca863f8e68995abe71b6169e231bdb9ba`，160×112 为
`2d5535c8be1d1b6a8fd103d019f935eee9f5b8e4eec2f948c46ae570702933d3`。
旧 J3MD Material 前后恢复也逐字节一致，shaderc 七份发行 artifact 校验通过。
日志为 `build/rgi-explicit-final-native.log`、`build/rgi-explicit-final-tests.log`。

最终 core 的隔离 AWT 预览（Java assertions 开启）新旧均正常退出，320×180
RGBA 全部 230400 字节一致。SDSM 1×/4×MSAA 初读、轮询、缓存复用和在途清理，
默认断言设置下新旧均正常退出，全部 2998 字节结果一致。
额外开启 assertions 时，新旧 SDSM 都在退出清理阶段触发同一
`NativeObjectManager.java:154` 断言；功能结果仍一致，但不能声称这项额外检查正常退出。
类加载记录确认使用最终 core，证据在 `build/rgi-explicit-final-interop`。
这仍是隔离 AWT 兼容性验证，不是完整 SDK 产品验收。

更广的材质、shader、scene 测试执行 376 项，349 项通过、27 项失败。
这 27 项在旧基线完全复现：MaterialMatParamTest 26 个 uniform 预期集合过时，
TechniqueGiSpecularOcclusionTest 一个 define 索引断言同为 `expected 51 / actual 55`。
隔离基线任务实际加载旧 Material/Technique/NullRenderer，失败名称与数据相同；
未为通过断言修改 GI 运行时或这些测试。证据为
`build/rgi-material-baseline/comparison.json`，不能将这次测试写成“全部 core 测试通过”。
