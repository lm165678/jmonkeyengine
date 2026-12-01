# RGI 并行、PSO 与执行线程讨论原文

归档日期：2026-12-01。以下按顺序保留从“可以沿当前 RGI 继续扩展”回复到用户归档请求的用户提问与正式回复；角色标题为归档标记，不属于原文。工具输出、内部分析、进度播报和界面选区元数据不在此正文范围内。以下方案尚未实现，不应作为已有功能说明。

## Assistant 1

**可以沿当前 RGI 继续扩展，但现在这一版还不能直接多线程调用。你提出的分层方向合理：FrameGraph 判断可并行的工作，RGI 表达录制与提交，后端决定如何执行和回退。**

我刚核对了源码：当前 `RGICommandContext` 仍属于渲染线程；FrameGraph 按依赖顺序执行；最小 VulkanDrv 使用单线程、单 command pool/command buffer，并在提交后等待队列空闲。这些需要扩展，不能把现有 Pass 直接放进线程池。

先区分三个概念：

| 并行方式 | 做什么 | 建议 |
|---|---|---|
| CPU 并行准备 | 剔除、排序、生成绘制数据 | 可先推进 |
| CPU 并行录制 | 多线程分别生成 command buffer | Vulkan 首要目标 |
| GPU 并行执行 | graphics/compute/transfer 工作重叠 | 后续独立优化 |

**并行录制不要求 GPU 同时执行。** 多线程可以分别录制，最后按依赖顺序提交。Vulkan 支持这种模式，但 command pool 需要按线程隔离；同一个 queue 的提交也必须满足外部同步要求。[Vulkan 线程规则](https://docs.vulkan.org/guide/latest/threading.html)、[队列规则](https://docs.vulkan.org/guide/latest/queues.html)

我建议采用下面的结构：

```text
FrameGraph：编译依赖、资源用途和生命周期
                    ↓
          生成录制任务与提交计划
                    ↓
      RGI 能力查询 + 独立命令上下文
           ↙                      ↘
支持并行录制                    不支持
多个线程各自录制               原渲染线程顺序执行
           ↘                      ↙
          按计划提交与插入同步
                    ↓
                  GPU
```

具体分五步实施。

**第一步：扩展 RGI 的命令上下文，先保留单队列提交。**

资源设备与命令上下文分开。一个设备可以创建多个独立录制上下文，每个上下文只由一个线程使用，各自持有 PendingState、临时分配区和录制状态。

能力不能只有一个“支持并行”开关，至少区分：

- 是否支持并行录制。
- 可用的 graphics/compute/transfer 队列能力。
- 是否支持所需的跨队列同步。
- 当前 Pass 是否允许在线程上录制。

OpenGL 保持当前渲染线程直接执行；Vulkan 可以多线程录制，再统一提交。**不要让 OpenGL 为了兼容新接口，额外构造一套逐 Draw 命令对象。**

**第二步：把 Pass 的准备和录制分开。**

这是当前最关键的前置工作。

现有 Pass 回调可能会修改共享的 `RenderManager`、Material/Shader uniform、forcedTechnique、渲染队列和资源缓存。**即使两个 Pass 在纹理依赖图上互不依赖，也不代表它们的 Java 回调线程安全。**

建议分为：

```text
Prepare：在所属线程完成场景访问和参数准备
    ↓
生成稳定的绘制数据、参数快照及资源引用
    ↓
Record：工作线程只读取这些数据，向自己的 RGI 上下文录制
```

普通 Geometry、Material 的应用接口可以继续保留；线程隔离由内部绘制数据适配完成。资源应保持有效直到 GPU 使用完成，不能只保持到录制结束。

**第三步：FrameGraph 分别管理“录制依赖”和“GPU 执行依赖”。**

两者不能混成一套简单的“前一个完成才开始下一个”。

例如：

```text
Shadow ─┐
        ├→ Lighting → Post
GBuffer ┘
```

Lighting 在 GPU 上必须等待 Shadow 和 GBuffer 的结果。但如果输入资源、描述符和参数已经确定，**CPU 可能提前录制 Lighting 的命令**，随后在提交时维护正确依赖。

所以 FrameGraph 应生成两份信息：

- 哪些 CPU 任务可以安全录制，以及准备数据的依赖。
- GPU 工作必须遵守的执行顺序、屏障与资源转换。

还要考虑隐藏副作用、外部资源、透明绘制顺序，以及临时资源别名复用。不能只看有没有显式 `after()`。

**第四步：支持拆分一个大 Pass，而不只并行不同 Pass。**

大型 GBuffer 或阴影 Pass 内部可能有大量 Draw；即使整个图很线性，也可以把其中的绘制批次分给多个线程录制，再按确定顺序组合。

Vulkan 可使用 secondary command buffer 等方式实现，但任务太小会增加调度和命令缓冲开销，需要设置粒度阈值。[Khronos 并行录制示例](https://docs.vulkan.org/samples/latest/samples/performance/command_buffer_usage/README.html)

**第五步：最后再接异步计算和多队列。**

当单队列并行录制正确、稳定且确有收益后，再让 FrameGraph 为合适的计算或上传工作选择独立队列，补齐资源布局、所有权转换和 semaphore 同步。

**多个队列不保证 GPU 更快。** 如果工作争用同一批 GPU 资源，或同步成本较高，反而可能下降。因此需要按 Pass、设备能力和实测决定，而不是 Vulkan 一律开启。

我建议的落地顺序是：

**先完善完整 Vulkan 单线程正确路径 → 隔离绘制数据与共享状态 → 多线程录制、单队列提交 → 大 Pass 分批录制 → 最后评估异步计算。**

每一步都保留串行参考路径，对比画面、CPU 提交、GPU 时间、P95 和显存；OpenGL 继续用原有直接执行路径。这样能实现你说的“支持就并行，否则顺序执行”，同时避免把线程安全和同步问题藏在一个能力开关后面。本次没有修改代码。

## User 1

因为Vulkan和dx12的优势要发挥出来，且一定要比opengl模式高效，而且后面还要利用好PSO对象加速，这块要怎么设计？得设计一种可以收集PSO的框架吧？先别改代码，告诉我方案

## Assistant 2

**需要，应该设计一套“PSO 描述、自动收集、运行记录、预热和缓存”的框架。** 它应放在材质/渲染路径与 RGI 之间，由后端完成真正的 Vulkan Pipeline 或 D3D12 PSO 创建。

但先明确性能目标：**Vulkan/DX12 应以降低 CPU 提交成本、改善多核利用和减少卡顿为目标，不能仅凭换 API 就保证所有场景超过 OpenGL。** 如果当前场景主要受像素着色、带宽或呈现限制，PSO 和并行录制未必提高平均 FPS。可以把“指定场景、相同画质下必须超过 OpenGL”作为验收门槛，未达标就继续优化。

PSO 的直接价值主要是**提前完成昂贵的管线创建，并复用结果**；它不会自动让同一份 PBR shader 的 GPU 运算变少。

我建议采用以下结构：

```text
J3MD / ShaderNode / Mesh 布局 / 渲染路径 / 质量配置
                         ↓
                 PSO 描述生成与收集
                   ↙             ↘
          资产加载时预测         实际绘制时记录
                   ↘             ↙
               可移植 PSO 清单
                         ↓
            去重、优先级、后台预热调度
                         ↓
                 RGI Pipeline 管理器
                 ↙               ↘
       VulkanDrv                  D3D12Drv
   VkPipeline / 驱动缓存      PSO / Pipeline Library
                 ↘               ↙
              绘制时取得已就绪句柄
```

**一、先定义稳定的 Pipeline Key，避免重复创建和变体爆炸。**

图形 Pipeline Key 应包含：

| 应进入 Key | 不应进入 Key |
|---|---|
| shader 阶段及编译变体 | Geometry 名称、对象地址 |
| 资源绑定布局 | 具体纹理对象、缓冲地址 |
| 顶点声明 | 世界矩阵、灯光数值 |
| 拓扑及必要的细分配置 | 普通材质颜色参数 |
| 混合、深度、光栅化等固定状态 | viewport/scissor 的具体值，若定义为动态状态 |
| 颜色/深度附件格式、MSAA | 渲染目标的实际实例和尺寸，除非特性确实要求 |
| specialization 等影响管线的配置 | 每帧变化的参数 |

还要区分两种 Key：

- **稳定描述 Key**：可写入文件，使用 shader 内容/变体和布局的稳定标识。
- **设备 Pipeline Key**：加入后端特性、固定/动态状态策略等实际创建条件。

计算管线单独定义 Key。不能把完整 Material 参数或所有 RenderState 字段不加区分地塞进去。

当前 RGI 已有这些描述的基础，但 OpenGL 的 legacy pipeline 缓存仍是按 Shader 管理的有限列表，**还不是这套完整的 PSO 管理系统**。

**二、采用“自动预测＋运行收集”，两种方式互补。**

只靠玩家把游戏跑一遍收集，会漏掉未走到的场景和状态；只靠枚举所有组合，又容易生成大量永远不用的管线。

自动预测应在**资产加载或准备进入场景时**触发，结合：

- 材质实际可用的 Technique 和 defines。
- Mesh 的顶点布局、蒙皮、Morph、实例化方式。
- 该物体可能参与的深度、阴影、Forward、GBuffer、velocity 等 Pass。
- 当前质量配置、附件格式和 MSAA。

FrameGraph/渲染路径提供 Pass 的输出契约，材质和 Mesh 提供 shader/布局，双方组合得到真正需要的 PSO。后处理和计算 Pass 也需要注册自己的管线需求。

同时在开发模式记录实际遇到的 Key、首次使用位置和缓存缺失，合并为项目的 PSO 清单。UE 也采用自动预缓存，并允许运行收集的 bundled cache 补足遗漏。[Epic PSO 预缓存说明](https://dev.epicgames.com/documentation/unreal-engine/pso-precaching-for-unreal-engine)

**三、分开保存三层缓存。**

| 层级 | 内容 | 用途 |
|---|---|---|
| Shader 缓存 | 编译后的 SPIR-V/DXIL、反射和布局信息 | 避免重复编译 shader |
| 可移植 PSO 清单 | 创建管线所需的稳定描述 | 随项目交付、跨机器重新创建 |
| 本机驱动缓存 | Vulkan pipeline cache、D3D12 缓存数据 | 加速本机后续创建 |

**PSO 清单可以交付到另一台电脑；驱动缓存不能假定跨 GPU、跨驱动版本通用。** 需要校验设备和缓存兼容信息，失效时自动重建。Vulkan 提供持久化 pipeline cache；D3D12 提供 Pipeline Library 和 cached PSO，但缓存可能因驱动或适配器变化失效。[Vulkan Pipeline Cache](https://docs.vulkan.org/guide/latest/pipeline_cache.html)、[D3D12 Pipeline Library](https://learn.microsoft.com/en-us/windows/win32/api/d3d12/nf-d3d12-id3d12device1-createpipelinelibrary)、[D3D12 缓存兼容性](https://learn.microsoft.com/en-us/windows/win32/api/d3d12/ns-d3d12-d3d12_cached_pipeline_state)

**四、预热要有优先级和明确的就绪策略。**

建议 Pipeline 管理器维护：

```text
未请求 → 排队 → 创建中 → 已就绪
                       ↘ 失败
```

同一个 Key 的并发请求合并为一个任务，不能让多个工作线程重复创建。

预热分为：

- **启动/关卡必需**：加载画面等待完成。
- **即将流入的区域或资产**：提前后台创建。
- **低概率变体**：低优先级处理，并记录首次缺失。

后台编译线程池必须限制 CPU 和内存占用，给游戏逻辑及命令录制留出预算。

对于“必须保持画面”的正式模式，**不能静默跳过物体或换成不等价 shader**。应尽量让必需 PSO 在资产激活前就绪；漏项发生时明确记录，必要时等待，并在下一轮补齐预热。编辑器则可以允许首次使用同步创建，优先保证所见即所得。

**五、Draw 热路径只取句柄，避免反复构造和查找完整描述。**

理想状态是：

```text
材质/布局/Pass/质量配置变化
          ↓
解析 Pipeline Key，申请或复用 Pipeline
          ↓
绘制数据持有有效的 Pipeline 引用
          ↓
每帧绑定 Pipeline → Bindings → Draw
```

Pipeline 查找和更新发生在相关状态变化时；不要每 Draw 都重新复制 RenderState、拼 Key、分配描述对象，再经过全局锁查缓存。

可以在允许重排的不透明绘制中结合 PSO、材质、资源绑定和深度排序，减少切换；透明绘制必须保留正确顺序。缓存淘汰还要考虑引用和 GPU 在途使用，避免频繁淘汰、重建或提前释放。

**六、它与并行录制配合，但职责分开。**

- PSO 预热系统负责让 Pipeline 提前就绪。
- FrameGraph 负责资源依赖和任务计划。
- 工作线程用各自上下文录制命令。
- 后端负责队列提交、屏障和完成跟踪。

不能把“首次创建 Pipeline”留给录制线程临时完成，否则多个工作线程可能同时等待编译，抵消并行收益。后台创建也需要遵守各后端的缓存同步规则。

**七、OpenGL 保留轻量路径，性能验收分两类。**

这套收集框架应允许按后端启用。OpenGL 可以复用预热信息，但不应为了统一接口增加每帧文件收集、任务调度、描述复制或全局锁。

验收也要分开：

- **冷启动/首次遇见**：PSO 覆盖率、缺失数、创建阻塞、加载时间、P95/P99 卡顿。
- **充分预热后**：CPU 准备与提交、GPU 时间、呈现、显存、四条路径画面和 FPS。

遵循现有路线图的 P0，先对齐分辨率、画质、输出和呈现方式。**PSO 系统主要解决创建卡顿；稳态超过 OpenGL，还要靠并行录制、有效批处理、绑定管理和精准同步共同完成。**

我的落地建议是：**先做稳定 Key 与统一 Pipeline 管理，再做资产预测和运行收集，接着做加载预热与本机缓存，最后与并行录制、流送和多队列结合。** 这样每一步都能单独验证收益。本次没有修改代码。

## User 2

还有一点，RGI命令的实际执行，应该要可以放到独立线程去和对应的图形API交互吧，这样就不会阻塞主线程，现在的架构上支持吗？先别改代码，另外，我看了UE5的RHI框架，它有一个RHICmdList.Bypass()的函数，这个函数作用是啥？以及UE5的RDG（framegraph）在excute()时每个pass的执行应该是通过RHICmdList.Bypass()来判断延迟到一个独立RHIThread去执行命令吧？

## User 3

ue5的rdg和rhi接口的交互方式是怎样的，jme目前的Framegraph和RGI的交互流程是怎样的，帮我画出来

## User 4

你先分析Bypass那个吧

## Assistant 3

**`RHICmdList.Bypass()` 的意思是“是否绕过 RHI 命令列表的录制，直接调用后端”。它本身不是“是否启用独立 RHIThread”的开关。**

我核对了你本地 UE5 源码，`DrawPrimitive` 的逻辑可以简化成：

```cpp
if (Bypass())
{
    // 当前调用线程直接进入后端
    GetContext().RHIDrawPrimitive(...);
}
else
{
    // 保存参数，录制一个待执行的 RHI 命令
    ALLOC_COMMAND(FRHICommandDrawPrimitive)(...);
}
```

对应源码：[RHICommandList.h](/D:/Sources/ue56dev2/Engine/Source/Runtime/RHI/Public/RHICommandList.h:3780)。

因此两种模式分别是：

```text
Bypass = true

渲染代码调用 RHICmdList.DrawPrimitive
                 ↓
直接调用后端 Context.RHIDrawPrimitive
                 ↓
        后端与图形 API 交互
```

```text
Bypass = false

渲染代码调用 RHICmdList.DrawPrimitive
                 ↓
录制 FRHICommandDrawPrimitive，保存参数
                 ↓
      后续执行这份 RHI 命令列表
                 ↓
调用后端 Context.RHIDrawPrimitive
                 ↓
        后端与图形 API 交互
```

**关键是：`Bypass = false` 只表示先录制，不能单凭这个值判断命令一定由独立 RHIThread 执行。** 后续在哪个线程执行，还由 RHI 执行器、线程配置、任务调度和提交/Flush 机制决定。没有独立 RHIThread 时，也可以录制后再执行。

你本地代码还明确约束了启用独立 RHIThread 时的 bypass 状态；相关逻辑中有：

```cpp
... && !IsRunningRHIInSeparateThread()
```

也就是不能简单理解成两个互不相关、随意组合的布尔开关。Epic 官方也将 bypass 描述为：禁用命令列表生成，回到渲染线程直接调用 RHI 的方式。[官方并行渲染说明](https://dev.epicgames.com/documentation/en-us/unreal-engine/parallel-rendering-overview-for-unreal-engine)

**你对 RDG 那部分的理解，需要调整一个位置：不是 RDG 对每个 Pass 调用一次 `Bypass()`，来决定把整个 Pass 丢给 RHIThread。**

更准确的关系是：

1. RDG 调度并执行 Pass 的 lambda，串行或并行录制由 RDG 自己的任务机制控制。
2. Pass lambda 调用 `RHICmdList` 上的绘制、绑定等方法。
3. **这些命令方法内部**根据 `Bypass()`，选择直接调用后端，还是录制 RHI 命令。
4. 录制好的命令列表，再由执行器调度执行；启用相应模式时，可以交给独立 RHIThread。

所以，**“Pass lambda 已经执行”不等于“里面所有后端 API 调用也已经执行”。** lambda 可能只是生成了一批 RHI 命令。

最后还要区分：这里录制的 **UE CPU 侧 RHI 命令列表**，和 Vulkan/DX12 的**原生 GPU command buffer/list**是两层。执行前者，可能是在生成后者；也不代表 GPU 已完成绘制。

对当前 jME 来说，`prepareShader`、PendingState 只是把状态推迟到 Draw 消费，**还没有实现 UE 这种可交给独立执行线程的 CPU 命令流**。因此目前不能仅加一个 `Bypass` 判断，就获得独立 RGIThread；还需要命令存储、参数快照、资源持有、执行器和同步机制。本次没有修改代码。

## User 5

所以实际上是可以参考Bypass机制，为false时先录制命令然后后续交给一个独立线程（RGIThread）来执行这RGI命令列表，对吧？然后录制时可以并行录制，然后执行时也可以丢给一个独立线程来执行，对吧？如果要这样改造，JME目前是可以把OpenGLContext挪到独立线程，然后在RGIThread来执行RGI命令列表，对吧？还是说这样改要把上层的geometry，mesh之类的都改一遍？

## User 6

先别改代码，告诉我方案

## Assistant 4

**对，这可以作为改造方向：并行录制多份 RGI 命令列表，再交给独立 RGIThread 执行。Geometry、Mesh 等上层对象不需要全部重写，但内部的参数传递、资源生命周期和上下文管理必须调整。当前架构还没有实现这套线程执行机制。**

另外，**“把 OpenGLContext 挪到新线程”不是唯一方案，也不一定是当前平台最合适的方案。**

**1. 建议支持两种命令执行模式**

```text
直接模式（类似 Bypass=true）
上层渲染 → RGI 调用 → 后端/API
```

```text
录制模式（类似 Bypass=false）

渲染准备线程
    ├→ 工作线程 A：录制命令列表 A
    ├→ 工作线程 B：录制命令列表 B
    └→ 工作线程 C：录制命令列表 C
                     ↓
           按依赖顺序发布命令批次
                     ↓
                 RGIThread
                     ↓
         执行命令列表，调用图形后端
                     ↓
                    GPU
```

这里每个录制线程有自己的命令列表和录制状态，不能共同修改当前的单一 PendingState。

**OpenGL 可以并行生成 CPU 命令，但对同一个上下文的实际 GL 调用仍应由一个所属线程按序执行。** Vulkan/DX12 后续还可以增加多个后端录制上下文，让原生 GPU 命令录制也并行；这与“一个 RGIThread 回放 CPU 命令”是进一步的扩展。

**2. OpenGLContext 能不能换线程？**

OpenGL 上下文存在明确的线程所属关系，不能同时在两个线程上作为 current 使用。以 GLFW 为例，移动时必须先在旧线程解除绑定，再在新线程绑定。[GLFW 上下文说明](https://www.glfw.org/docs/latest/context_guide.html)

但我刚核对了你当前 jME：独立窗口已经使用 **SDL3**，还有 AWT Canvas 和 HDR 嵌入路径。SDL3 的窗口、事件处理及上下文操作有自己的线程约束，不能直接套用 GLFW 的做法。[SDL3 上下文线程要求](https://wiki.libsdl.org/SDL3/SDL_GL_MakeCurrent)、[SDL3 事件线程要求](https://wiki.libsdl.org/SDL3/SDL_PumpEvents)

因此我建议优先采用这个方案：

**保留现有上下文所属线程，让它成为后端执行线程；把游戏更新、渲染准备和命令生成从这个线程逐步分离出去。**

这样可以达到同样的流水线效果，同时减少上下文迁移、LWJGL 线程本地 capabilities、窗口呈现及平台兼容问题。窗口事件和呈现具体放在哪里，按 SDL/AWT 各自的契约安排；不要求线程名称和职责完全照搬 UE。

如果某个平台适合真正迁移上下文，可以作为该平台的实现，但不能作为所有平台的统一假设。

**3. Geometry、Mesh、Material 的应用接口可以保留**

应用仍然可以这样写：

```java
Geometry geometry = new Geometry("Box", mesh);
geometry.setMaterial(material);
rootNode.attachChild(geometry);
```

需要改的是它们向后端交付数据的方式：

```text
可变 Scene / Geometry / Material
                ↓ 所属线程读取
       本帧稳定的绘制数据与参数
                ↓
           RGI 命令列表
                ↓
       后端执行时不再读取可变场景
```

例如，录制命令时不能只保存一个共享的 `Shader` 引用，等 RGIThread 执行时再读取其 uniform——那时它可能已经被下一个 Geometry 覆盖。

需要明确处理：

| 数据 | 交付方式 |
|---|---|
| 矩阵、灯光、材质参数 | 写入本批次参数快照或帧分配区 |
| Mesh/Texture 上传内容 | 复制、保留版本或转移明确的使用权 |
| Pipeline、纹理、缓冲等资源 | 保持引用和有效期直到相应使用结束 |
| 资源删除 | 延迟到 CPU 命令及 GPU 使用均结束 |
| 读回、查询等同步调用 | 提供完成句柄，必要时显式等待 |

这主要是**渲染适配层和资源管理层改造**。Geometry/Mesh 可能需要补充版本或生命周期支持，但不意味着重写整个场景系统、资产格式或用户代码。

**4. 不能把所有旧调用机械地异步化**

当前还有立即资源绑定、上传、读回、原生互操作，以及 SDK 私有预览/捕获上下文。

建议明确分类：

- **可录制操作**：绑定、Draw、Dispatch、屏障等。
- **异步资源操作**：创建、上传、删除，定义就绪和完成状态。
- **同步边界**：读回、必须立即取得结果的查询、上下文重建和关闭。
- **兼容操作**：仍按原线程语义执行，必要时先完成已有命令批次。

多上下文还应保留各自的状态和所属关系，不能让一个全局 RGIThread 随意操作所有 SDK 上下文。

**5. 独立线程能减少阻塞，但不会消除等待**

建议设置有限的在途帧数和命令队列容量，让：

```text
CPU 准备第 N+1 帧
        与
RGIThread 提交第 N 帧
        与
GPU 执行已提交工作
```

形成重叠。队列满、资源尚未就绪、同步读回和 resize 时仍可能等待。不能无限堆帧，否则输入延迟和内存都会增加。

命令存储也应使用可复用的分块缓冲和帧分配区，避免 Java 每条命令创建对象或 lambda。

**我的建议是：先实现可切换的直接/录制执行器，在单线程下验证回放与直接路径一致；然后接入独立执行线程；最后开放安全的并行录制。** 保留原直接路径作画面和性能基准，逐步覆盖独立窗口、AWT、HDR、捕获和资源释放。

因此，**上层 API 可以基本保留；真正需要系统改造的是“可变场景数据如何变成可异步执行的命令”，而不只是增加一条线程或移动 OpenGLContext。** 本次没有修改代码。

## User 7

从这里到后面的所有内容原封不动写到.md中，提醒我后面优化
