# RGI graphics pipeline 内容标识

`RGIPipelineKey` 是 2026-12-04 定义的独立内容标识。2026-12-13 增加的 [PSO 采集和预热接口](../jme3-vulkan/README.md#pipeline-collection-and-preloading) 复用其规范化编码。原 `forGraphics` 的摘要和使用方式保持不变。

## 用途和输入边界

`RGIPipelineKey.forGraphics(shaderDescriptor, graphicsDescriptor, compileProfile, resourceLayoutFingerprint)` 以内容生成版本化 SHA-256。它不访问图形上下文，可在资产准备线程使用；应在 shader/管线描述确定时缓存结果，不能放进每个 Draw 的热路径。结果只持有 digest 字节及字符串，既不持有设备资源，也不需要释放。

| 纳入内容标识 | 不纳入 |
|---|---|
| 实际展开 import 后的 shader 文本、defines、language、stage | native ID、Java 对象地址、对象 `hashCode()`、程序句柄 |
| 最终固定 RenderState，包含 stencil reference/mask、blend equations/factors、depth function、line width | `apply*` 合并标志、`cachedHashCode` |
| 顶点 location/binding/semantic/format/components/stride/offset/instanceSpan/normalized | 顶点、索引、纹理和其他 GPU 资源的内容 |
| topology、patchVertices、颜色附件有序格式列表、深度附件格式、samples | framebuffer 实例、窗口/viewport 尺寸、每 Draw 的 uniform 数值 |
| 调用方提供的 compile profile 和 resource layout fingerprint | 由当前绑定资源地址推导的临时布局标识 |

**调用方必须先合并好最终 RenderState。** key 不解释 `apply*`，也无法判断某份 additional state 是否已经正确 resolve。所有储存的固定参数都保守纳入，包括功能关闭时留下的 stencil/blend/poly-offset 参数；这可能产生更多 key，但不会因为忽略潜在状态而误合并。废弃的 alpha-test、point-sprite getter 是常量，不代表独立固定状态。

shader descriptor 必须与实际 program 相符。`graphicsDescriptor.program` 是不透明句柄，key 不检查其内容；允许 `null` program，以便在设备编译前生成内容标识。这个 API 不验证 shader 是否可链接或某个后端是否支持目标格式、采样数、拓扑。

`compileProfile` 和 `resourceLayoutFingerprint` 都必须显式提供非空稳定字符串：

- compile profile 应覆盖编译器及版本、编译选项、后端源码转换、特性回退、specialization 和 fixed/dynamic-state 策略。只写一个不随策略变化的 `vulkan` 或 `opengl` 不足以保障后续缓存正确。
- layout fingerprint 应覆盖资源类型、绑定位置、可见 shader stages、数组数量、块大小/布局及策略版本。它可以来自上层 canonical layout 的摘要；当前 API 不替调用方发现这些信息。
- 设备/驱动二进制缓存还需自己的兼容性标识。一个内容 key 相同，不表示不同 GPU 或不同驱动可以直接复用原生 pipeline binary。

## 使用

完整英文 Javadoc 和带中文步骤的代码位于 `RGIPipelineKey`。普通游戏仍使用 Material/J3MD；这个 API 面向管线准备和将来的清单工具。

```java
// 第一步：使用实际已经展开的 shader 源码描述；不要只传文件路径。
RGIShaderProgram.Descriptor shaders = obtainExpandedShaderDescriptor();

// 第二步：先合并基础与追加状态，再创建 immutable graphics descriptor。
RenderState resolved = baseState.copyMergedTo(additionalState, new RenderState());
RGIGraphicsPipeline.Descriptor graphics = new RGIGraphicsPipeline.Descriptor(
        program, vertexLayout, resolved, RGIGraphicsPipeline.Topology.TRIANGLES, 0,
        new Image.Format[]{Image.Format.RGBA8}, Image.Format.Depth, 1);

// 第三步：传入与实际编译和资源布局一致的稳定策略标识。
RGIPipelineKey key = RGIPipelineKey.forGraphics(shaders, graphics,
        compileProfile, resourceLayoutFingerprint);
String manifestIdentity = key.toString();
byte[] digestCopy = key.getSha256();

// 第四步：输入改变时生成新 key；旧 key 不变，不需要 close。
```

读取来源数据时，调用方不得让其他线程同时修改它们。descriptor 自己复制数组和状态；key 计算完毕后不再保留来源对象。`getSha256()` 返回独立的 32 字节副本，修改它不会影响 key。

## 编码版本 1

字符串格式为 `rgi-graphics-v1:sha256:<64 位小写十六进制>`。保存摘要时也必须保存版本，推荐直接保存整个字符串。

binary 编码依次包含：domain 字符串 `jMonkeyEngine/RGI/GraphicsPipeline`、32 位版本号、compile profile、layout fingerprint、shader stage 列表、topology、patchVertices、samples、颜色格式列表、是否有深度格式及其值、顶点声明、固定 RenderState。

- 所有字符串使用 UTF-8，前面为 32 位字节长度。整数采用 big-endian，boolean 为单字节 0/1，float 为 IEEE-754 32 位原始有限数值位表示；正负零不同。NaN/Infinity 拒绝。
- enum 编码名称，不使用 ordinal。shader stage 按 type name 排序；同一 type 出现两次会拒绝。顶点属性按 location 排序；同一 location 出现两次会拒绝。color attachment 的顺序保留，因为它表示不同输出槽位。
- shader source/defines/language 的大小写、空白、换行保持原样，不重新排列 defines。含孤立 UTF-16 surrogate 的字符串会拒绝，避免 UTF-8 替换字符造成不同输入被错误合并。
- RenderState 编码顺序为 wireframe、cull mode、depth write/test、color write、blend equation/equationAlpha/mode、poly-offset factor/units/enabled、stencil enabled、line width、depth function、front 三个 stencil operation、back 三个 operation、front/back stencil function、front/back reference、front/back mask、RGB source/destination factor、alpha source/destination factor。
- 未来增加会影响管线的固定字段、改变排序或归一化规则时，必须审查编码并更新版本。不能维持旧版本号却修改相同输入的编码方式。

`forGraphics` 提供包含编译策略与资源布局指纹的内容标识。清单使用 `RGIPSODescriptor` 自己的可移植键，包含版本、源码适配模式、规范化的 shader 输入和已解析的管线状态。清单条目引用 `objects/<key>.pso` 中的完整描述。目标机器根据自身能力编译和反射布局，原生缓存独立校验设备和驱动。两种摘要不可互换。

## 验证

定向测试：

```powershell
.\gradlew.bat :jme3-core:test --tests com.jme3.renderer.rgi.RGIPipelineKeyTest
```

测试覆盖不同对象同内容、shader/vertex canonical 顺序、重复声明拒绝、每个 shader 输入、9 个顶点字段、目标格式及组装参数、30 个实际固定 RenderState 字段、apply/cache 标志排除、源码及返回 digest 后续修改、compile/layout 区分、长度前缀边界、Unicode、浮点、locale 和固定 v1 摘要。

Java 测试中固定 fixture 的 v1 摘要为 `ffa04759af848d14178ad29c150081a2d89ebcfd8c44a2b3fe16a24cb824a857`。已用独立 UTF-8/big-endian primitive 编码重新构造同一 fixture，完整 canonical bytes 与 Java 编码一致。具体运行日志保存在本机 ignored 目录 `build/rgi-pipeline-key-check/`，不会运行 GPU 或 SDK。

RenderState 测试反射枚举所有非 static、非 apply、非 cached 字段并逐项改变。将来加了新固定字段却遗漏 key 编码时，测试会失败，要求重新审查契约。它不意味着阶段 1 的普通 Material 链、生命周期与多线程适配已经全部完成。
