# RGI 第一阶段：OpenGL 后端迁移与 Vulkan 公共接口验证

本文保留第一阶段验收记录。后续实际绘制提交已改为 Pipeline / Bindings /
VertexInput / Draw，由 OpenGL PendingState 在提交点消费。最新实现、
立即调用弃用迁移、共享 GLSL 和两场景四路径对照见
[RGI 显式绘制接口](RGI_EXPLICIT_COMMANDS.md)。下文第一阶段数值不是后续阶段的复测结果。

本轮使用 **RGI（Render Graphics Interface）**。公共接口为 `RGIInterface`，命令以 `RGI` 开头，新增后端资源为 `RGIBuffer`、`RGITexture`、`RGIRenderTarget`、`RGIPipeline`、`RGIFence`。具体后端名称是 **`OpenGLDrv` 和 `VulkanDrv`**，不是 `Driv`，也不添加 `RGI` 类名前缀。

## 已实现的边界

```text
Material / J3MD / J3M / J3O / RenderManager / FrameGraph / Pass
                                ↓
                 Renderer / RGIRenderer 兼容适配
                                ↓
                         RGIInterface
                    ↙                       ↘
          OpenGLDrv（现有管线）      VulkanDrv（资源命令子集）
                    ↓                       ↓
          原有 GL / GLExt 绑定           LWJGL Vulkan
```

- 现有 `GLRenderer` 保留构造器和公开调用入口，成为 `RGIRenderer` 的兼容外壳。实际 OpenGL 状态缓存、上传、绘制、计算、读回和清理移到 `OpenGLDrv`。LWJGL2/3、Android、iOS 原来的创建入口仍有效；窗口呈现的兼容类型判断仍成立。
- 原有材质、shader、资源序列化格式和 FrameGraph 调度不做格式转换。引擎资源描述仍通过 RGI 兼容命令传入后端，普通应用不需要将 `Texture`、`Mesh` 或 `Shader` 改成新的低层句柄。
- SDSM 的原有 OpenGL compute、fence 和读回实现移入 `OpenGLSdsmFitter`，上层通过 `RGISdsmFitter` 服务使用。原来的显式 GL 构造器继续兼容。
- FrameGraph、GPU Scene 和体积雾的 shader 写入屏障改为 `RGIBarrier` 用途标志。OpenGL 在静态表中预计算所有组合，提交时查表；GL 屏障位和原生 ID 别名操作留在后端。GPU Scene 用 `shareVertexBufferStorage` 绑定已有存储，不在上层复制 GL ID。
- `TextureImage` 的实际 image binding 移入后端。旧 `bindImage` / `getGlEnum` 和 `Renderer.memoryBarrier(int)` 保留为显式兼容入口；新路径使用中立用途接口。兼容入口的存在不代表可以在新 Pass 中继续增加 GL 依赖。
- `NativeObject` 继续使用原有 `Renderer` 删除协议，驱动持有一次性创建的适配器，未增加每 Draw 的描述对象、命令列表或上传副本。

## 使用与恢复

默认仍是现有 OpenGL 上下文，无需增加设置。照常创建 `.j3md` 材质、加载 `.j3m` / `.j3o`，以及切换 Forward、Deferred、TiledDeferredCPU、TiledDeferredGPU。正常使用不需要直接取得驱动。

```java
// 第一步：沿用原有上下文设置。
AppSettings settings = new AppSettings(true);
settings.setRenderer(AppSettings.LWJGL_OPENGL43);
app.setSettings(settings);

// 第二步：在 simpleInitApp 中照常加载原有资产。
Spatial scene = assetManager.loadModel("Scenes/TestScene2.j3o");
rootNode.attachChild(scene);

// 第三步：继续使用已有材质与管线，切回 Forward 的 API 不变。
renderManager.setRenderPath(RenderPath.TiledDeferredGPU);
renderManager.setRenderPath(RenderPath.Forward);

// 第四步：仅低层扩展需要取得 RGI；上下文负责初始化和销毁。
RGIInterface rgi = ((RGIRenderer) renderer).getRGI();
```

所有操作沿用当前渲染线程；本轮没有增加独立 RGI 线程或并行命令录制。资源属于创建它的上下文，不可跨驱动共享。正常关闭仍由应用上下文执行 `cleanup()`，扩展不要重复初始化或销毁驱动。

恢复旧的应用接口只需继续调用 `Renderer`；它一直可用。用于性能对照的旧实现保存到独立基线类目录，没有把第二套老渲染器复制进运行时或增加每帧开关。不要用 `VulkanDrv` 替换普通应用 Renderer 来加载旧场景：完整 Vulkan 材质和呈现管线尚未实现。

## Vulkan 验证范围

可选模块 `jme3-vulkan` 使用固定版本的官方 LWJGL Vulkan 绑定。普通 OpenGL 运行不创建 Vulkan 实例、设备或资源，也不加载 Vulkan 后端。示例的 Vulkan runtime 配置单独启用此模块。

`RGICommands` 是 `RGIInterface` 继承的低层扩展子集。两个后端使用同样的类型和提交 API，覆盖线性 RGBA8 纹理、顶点/索引缓冲、带偏移的索引实例绘制、管线、离屏目标、显式目标用途转换、上传、读回和销毁。原生句柄不暴露到公共资源对象。

第一阶段以 GLSL / SPIR-V 双变体验证；后续示例已迁移为同一份 GLSL，由 Vulkan
创建 program 时编译 SPIR-V。显式 SPIR-V 输入仍是高级扩展入口。
它不替代普通材质的 `.j3md` 声明方式，也不代表 Vulkan 已能执行所有原有 J3MD shader。

后续工作包括 Vulkan 交换链/窗口呈现、通用材质 shader 翻译、更多资源与管线状态、FrameGraph 的逐资源访问/图像布局跟踪、完整渲染路径与 SDK AWT 嵌入。当前 FrameGraph shader 写入屏障仍是全资源发布语义，不能代替 Vulkan 完整的布局和队列同步。

## 可复现入口

```powershell
# 普通材质、J3O 往返、四条渲染管线、GPU Scene、后处理、目标重建和恢复。
.\gradlew.bat :jme3-examples:rgiRendererParitySmoke

# 同一资源命令分别在 OpenGL 与 Vulkan 上执行，输出像素散列与 RGBA 文件。
.\gradlew.bat :jme3-examples:rgiOpenGLResourceSmoke
.\gradlew.bat :jme3-examples:rgiVulkanResourceSmoke

# 兼容状态缓存、资源释放以及 FrameGraph 行为。
.\gradlew.bat :jme3-core:test --tests "com.jme3.renderer.opengl.*" --tests "com.jme3.renderer.framegraph.*" --tests "com.jme3.util.NativeObjectManagerDisposalTest"
```

入口类是 `jme3test.renderpath.TestRGIRendererParity` 与 `jme3test.renderer.TestRGIResources`。具体能力、命令行、线程和生命周期说明也写在对应源码 Javadoc 中。SDK 产品由用户构建；此验证不打包、安装或启动 SDK。

## 验收记录

2026-11-30，Windows x64 / RTX 5060 Ti / NVIDIA 576.88 / OpenGL 4.5 / LWJGL 3.4.3 / Java 25（源码目标 Java 11）。基线为 `fd0e1c268` 加原有 `HorizonAO` 工作区修正，候选使用同一份 shader 修正，不把其他任务的画面变化算作 RGI 差异。用户场景只读，运行前后验证了文件散列。

### 画面、接口和生命周期

- TestScene2 的 Forward、Deferred、TiledDeferredCPU、TiledDeferredGPU 各自相对于自己的旧实现，在 2560×1440 离屏 A–B–B–A 对照中 **RGBA 全图逐字节一致**。延迟路径保持 70 deferred / 0 forward，没有新增 Forward 回退。
- TestScene2 四路径及 TestScene8 TiledGPU 的全屏对照也逐字节一致；TestScene8 保持 66 deferred / 0 forward。
- 真实 AwtPanelsContext / OpenGL 3.2 中，PBR 纹理球体（Metallic 0.25、Roughness 0.45、三线性棋盘贴图、方向光）的 320×180 基线/候选画面逐字节一致。测试了嵌入上下文和材质绘制，没有启动 SDK 产品。
- 公共示例验证了 J3MD 材质、J3O 二进制往返、四路径切换、GPU Scene、FXAA、离屏目标 resize，以及恢复初始 Forward 后逐字节一致。
- 原生 SDSM 对照覆盖 Depth32F 的 1×／4×MSAA、初次拟合、非阻塞读取、连续提交后读取最新结果、缓存复用、在途任务清理。所有返回浮点数据一致，清理后 `GL_NO_ERROR`。
- 472 项相关单元/架构测试与后续 17 项 GPUScene 测试分批通过，共 489 项，包含 107 个原有 GLRenderer 公共/受保护声明的兼容检查。18 个陈旧测试夹具失败先在旧实现复现，再修正夹具；修正后的对应 134 项也在旧实现通过，没有为迎合测试改变运行时算法。
- 正式 Gradle 引擎、可选 Vulkan 模块及示例编译通过；OpenGL/Vulkan 两个资源 smoke 通过，相同命令两种尺寸输出逐字节一致。错误线程、外来/已销毁资源、无效缓冲、上传异常回收、未结束 pass 的异常清理和恢复原材质绘制也已覆盖。详见 [资源后端验证](RGI_RESOURCE_BACKENDS.md)。

### 2K 全屏性能

SDL 无边框全屏 2560×1440，VSync 与引擎限帧关闭，固定场景与模拟时间。每个配置按 A–B–B–A 顺序运行，各次预热 1000 帧、采样 1200 帧；计时期间暂停其他编译及 GPU 诊断。下表帧时间为两次 run 中位数的平均，FPS 为它的倒数，不是显示器刷新率。

| 场景／管线 | 旧实现帧时间 ms | RGI 帧时间 ms | 旧 FPS | RGI FPS | 差值 |
| --- | ---: | ---: | ---: | ---: | ---: |
| TestScene2 / Forward | 2.58420 | 2.58805 | 386.97 | 386.39 | −0.58 |
| TestScene2 / Deferred | 3.08980 | 3.07480 | 323.65 | 325.22 | +1.58 |
| TestScene2 / TiledDeferredCPU | 3.15025 | 3.17750 | 317.44 | 314.71 | −2.72 |
| TestScene2 / TiledDeferredGPU | 3.16585 | 3.15565 | 315.87 | 316.89 | +1.02 |
| TestScene8 / TiledDeferredGPU | 4.21640 | 4.14915 | 237.17 | 241.01 | +3.84 |

初轮所有配置的 FPS 差值处于用户给定的 ±5 帧范围。GPU 中位时间分别为：Forward 2.434800→2.437232 ms，Deferred 2.955872→2.958944 ms，TiledCPU 3.041648→3.042288 ms，TiledGPU 3.000976→2.999472 ms，Scene8 TiledGPU 3.949392→3.926960 ms。这些小幅波动不作为优化收益宣称。

初轮 TiledCPU 整帧 P95 的 run 平均为 7.0977→7.9651 ms，而 GPU P95 为 3.076064→3.071168 ms。因此追加了两项定向诊断，保留全部初轮记录：

- 1000 帧预热、3000 帧采样的 ABBA：中位数换算 FPS 为 315.71→316.66。逐 run 整帧 P95（A1/B1/B2/A2）为 8.8763/8.9570/8.7997/7.4201 ms，GPU P95 仍在约 3.07 ms。超过 7 ms 的慢帧同时包含应用回调等待和帧外等待，不能直接归因于 shader 或新增 Java 运算。
- 10000 帧预热、3000 帧采样的独立 A/B：帧中位数 3.2443→3.1985 ms（308.23→312.65 FPS），P95 3.9332→3.7400 ms；超过 7 ms 的慢帧 8→2。画面仍一致。初轮的 8–9 ms 尾部没有在长预热诊断中重现，未确认稳定的 RGI 长帧回退；也没有将这项变化归为 RGI 优化。

后一次启用了可选 `ThreadCpuTiming`（正常工具运行默认关闭）。本机线程 CPU 计时只出现 0 / 15.625 ms 量化；整段 CPU 累计为 2906.25→3875 ms，同时回调 wall 均值 3.277→1.345 ms、帧外间隙 0.041→1.949 ms。等待位置明显变化，这两次记录不足以给出纯 Java 提交成本的精确因果结论，**不宣称 CPU 零开销**。诊断数据在 `build/rgi-parity-tiledcpu-repeat` 和 `build/rgi-parity-tiledcpu-threadcpu`。

`cpu_submit` 是应用回调区间，包含驱动等待，不等于纯命令提交成本；`platform_gap` 是 EndFrame 到下一帧 BeginFrame 的区间，包含呈现和调度，不等于纯 swap 调用。等待会在两个区间间移动，不能据此声称 CPU 优化。GPU query 不包括应用回调后的窗口呈现。日志中的 P95 汇总是两次 run 的 P95 平均，不是合并样本后的 P95。

证据保存在忽略的 `build/rgi-parity-fullscreen/{per-run-summary.csv,paired-summary.csv}` 及逐 run 日志/图像，离屏对照在 `build/rgi-parity-native`，AWT/SDSM 在 `build/rgi-verification`。可使用已加入源码目录的工具重新生成，不依赖这些本机缓存作为功能交付：

```powershell
.\tools\verify-rgi-parity.ps1 -JavaHome C:/Java/jdk-25.0.5+8 `
    -AssetRoot D:/MyWorks/Jme3/Projects/TestGame/assets `
    -DependencyClasspathFile build/rgi-verification/dependencies.txt `
    -NativeFolder build/rgi-verification/natives `
    -BaselineRevision fd0e1c268 `
    -ResourceOverrides jme3-effects/src/main/resources/Common/MatDefs/Post/Cinematic/HorizonAO.frag `
    -Scenes Scenes/TestScene2.j3o,Scenes/TestScene8.j3o `
    -Paths TiledDeferredGPU -Display -Fullscreen
```

依赖清单、原生库目录、JDK 和资产路径需要对应当前机器；不要为了复现基线覆盖用户资产。工具为每次编译创建独立类目录，图像不一致直接失败，在计时结束后输出逐样本 CSV。代码运行性能不依赖此工具。

### 尚未覆盖

这些结果限定于上述机器和配置。完整 SDK 产品、Windows scRGB/HDR 呈现、其他操作系统/显卡、Android/iOS 实机及全部应用组合没有在本轮做完整性能验收。Vulkan 尚无完整材质/FrameGraph/窗口/SDK 实现。源资产和 SDK 产品未改写，SDK 的引擎导出与产品构建仍由用户执行。
