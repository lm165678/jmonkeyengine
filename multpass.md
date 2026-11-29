# 声明式物体多 Pass 设计对话原文

归档日期：2026-11-28。

归档范围：从用户标注的助手完整回复（消息 `msg_0647288956f8803c016b0ae096fdfc87d0bd4f78aee6ed337e`，起始文字“可以实现。我的建议是增”）开始，到本次归档请求为止，共六条用户／助手可见消息。下面的消息标题和分隔线是归档标记，消息正文保留原文、拼写、Markdown、代码和链接。工具调用、内部分析与子代理消息不属于对话正文。

状态：以下为设计讨论，未实现。实施待办和接续提醒见 [RENDERING_QUALITY_ROADMAP.md](RENDERING_QUALITY_ROADMAP.md)。

---

## 1. 助手

**可以实现。我的建议是增加“材质 Pass 声明＋管线调度”，内部为一个物体生成多条绘制记录，并支持每条记录重复绘制。** 这样能覆盖你说的跨 Opaque／Transparent、GBuffer 多 Pass，以及毛发 Shell 循环。

这需要引擎和 SDK 增加一次通用支持。完成后，材质作者通过 J3MD 和 ShaderNode 配置，不必再写 Java。

其他引擎的做法可以借鉴：

- **Unity** 的 ShaderLab 支持多个 `Pass`，每个 Pass 有独立 shader 和渲染状态。但实际执行由管线和 `LightMode` 标签决定，不能认为所有管线都会顺序执行所有 Pass。另外，`Queue` 通常属于 SubShader／材质层级，并非任意 Pass 都能独立切换队列。[Pass 定义](https://docs.unity3d.com/cn/6000.0/Manual/writing-shader-create-shader-pass.html)、[URP Pass 标签](https://docs.unity.com/en-us/engine/6000.6/manual/materials-and-shaders/shaders/writing-custom-shaders-urp/use-built-in-shader-methods/urp-shaderlab-pass-tags)
- **Godot** 的 `next_pass` 会用另一个材质再次绘制同一物体，但不保证紧接上一 Pass；仍受不透明／透明分类、优先级和距离排序约束。核对本地 Godot 源码后，它也是给同一几何实例增加内部绘制记录，没有创建场景节点副本。[Godot Material 文档](https://docs.godotengine.org/en/stable/classes/class_material.html#class-material-property-next-pass)

我建议 JME 这样设计。

1. **场景中保留一个 Geometry，内部展开绘制记录。**

   每条记录引用原物体，并保存：

   ```text
   原 Geometry／Mesh／姿态
   材质参数引用
   Pass ID、目标 Technique
   管线用途、队列、排序信息
   重复次数、当前迭代索引
   Pass 局部参数覆盖
   ```

   这能达到你“多个副本分别绘制”的效果，同时共用变换、骨骼更新、Lightmap 和运动历史。真实复制 Geometry、Control、Material 会增加同步和生命周期问题。

2. **把管线用途、队列和 LightModel 分开。**

   | 配置 | 决定什么 |
   |---|---|
   | `Role` | 表面、阴影、深度、运动向量等用途 |
   | `Queue` | 不透明、透明、后处理之后等调度位置 |
   | `Technique` | 当前绘制使用哪组 shader 和状态 |
   | 现有 `LightModel` | SinglePass／MultiPass／PBR 等灯光提交方式 |
   | `Repeat` | 同一个 Pass 重复多少次 |

   几何多 Pass 调度应放在现有光照 Logic 外面，保留每个 Technique 原有的 LightModel。这样不必让一个 `FurShellLogic` 同时承担所有光照模式。

3. **J3MD 使用显式 Pass 列表，`NextPass` 可以作为编辑器连线形式。**

   下面只是拟议语法，当前还不支持：

   ```text
   RenderPasses {
       Pass Body {
           Role Surface
           Queue Opaque
           ForwardTechnique BodyForward
           GBufferTechnique BodyGBuffer
       }

       Pass Shells {
           Role Surface
           Queue Transparent
           ForwardTechnique FurForward
           Repeat FurLayerCount
       }
   }
   ```

   它表达的是：

   - Forward 下，Body 使用 `BodyForward`。
   - Deferred 下，Body 使用 `BodyGBuffer`。
   - Shells 在透明场景阶段使用 `FurForward`，重复 `FurLayerCount` 次。
   - ShaderNode 可以读取 `PassIndex`、`PassCount`，计算每层外扩位置。

   底层把声明编译成执行计划。即使编辑器提供 `NextPass`，也要检查循环引用、缺失 Technique 和不合法的阶段依赖，避免运行时递归追链。

4. **GBuffer 按用途解析 Technique，不能继续把所有绘制硬改成同一个名字。**

   当前强制选择的名称实际是 `"GBuffer"`。

   新系统中，GBuffer 阶段应查询材质的表面 Pass 列表，为每条记录取得它指定的 `GBufferTechnique`。这样同一物体可以依次执行 `BodyGBuffer`、`CoatGBuffer` 等不同 Technique。

   旧材质没有 Pass 声明时，继续沿用 `"GBuffer"`，保持兼容。阴影、深度和运动向量也分别选择自己的 Pass，不能在阴影阶段把整条颜色 Pass 链一起执行。

   **不过，多次写 GBuffer 不等于支持多层透明毛发。** 标准 GBuffer 仍主要保存最前面的可见表面。透明 Shell 的多层光照累积可以放到 Forward 透明阶段；需要 Deferred 毛发着色时，还要设计匹配的写入与解码。

5. **同阶段保留局部顺序，跨阶段服从全局顺序。**

   例如两个物体 A、B，各自都有 Body 和 Shells，应先完成不透明表面，再绘制透明部分：

   ```text
   A.Body、B.Body
        ↓
   完成不透明光照
        ↓
   按透明排序绘制 A.Shells、B.Shells
        ↓
   后处理
   ```

   同一个 Shell 组内部可以保持层次顺序。不能因为 A 声明了 `NextPass`，就把 A 的透明毛发提前画到 B 的不透明表面之前。

   另外，JME 的 `Translucent` 是特殊的后处理之后队列。需要参与 TAA／超分的普通毛发应使用 `Transparent` 或明确的后处理前阶段。

6. **复用已有 RenderState，但每次绘制都要重新应用正确状态。**

   你提到的每个 Technique 默认渲染状态，JME 已经支持 `RenderState`，可以直接复用，再补上按 Pass 的材质覆盖。

   这里有个实际问题：现有逐灯 Logic，以及部分 SinglePass 灯光分批逻辑，会切换到加法混合。因此 `Repeat` 不能只是裸调用原 Logic N 次；每次迭代必须重新准备对应的材质参数和渲染状态，避免上一层留下的状态影响下一层。

ShaderNode 编辑器可以增加一个 **Pass 列表**：每个 Pass 编辑自己的节点图、用途、队列、渲染状态和重复次数，共享材质参数。重复 Shell 只需一个节点图，不需要建立几十份图。

落地时还必须接入 GPU Scene 的 Pass 分组、毛发外扩包围体，以及各层位移的运动向量。**不需要为每个物体或每层创建一个 FrameGraph 节点**，FrameGraph 仍按阶段组织，阶段内部消费这些绘制记录。

这轮仅核对源码和讨论设计，没有修改代码。

---

## 2. 用户

但是GBuffer阶段定义Mutlpass如何搞？因为延迟渲染会强制该阶段所有物体启用GBufferTech，是不是可以根据你说的单独在j3md里配置RenderPasses{}结构，然后指定GBufferTechnique要用哪个Tech，这样即使该物体的Mutlpass都是GBuffer阶段进行，也可以通过GBufferTechnique实现每个副本物体使用指向的GBufferTechnique来绘制？

---

## 3. 助手

**对，就是这个设计。把“当前是 GBuffer 阶段”和“本次 draw 使用哪个 Technique”分开。**

`RenderPasses` 声明该物体有哪些绘制，`GBufferTechnique` 决定每次绘制采用哪个 Technique。例如下面的拟议语法，仅展示 Deferred 相关配置：

```text
RenderPasses {
    Pass Base {
        GBufferTechnique GBufferBase
    }

    Pass Detail {
        GBufferTechnique GBufferDetail
    }

    Pass Coat {
        GBufferTechnique GBufferCoat
    }
}
```

同一个物体 A 会展开为三条内部绘制记录：

| 绘制记录 | 引用的物体 | 实际使用的 Technique |
|---|---|---|
| A.Base | A | `GBufferBase` |
| A.Detail | A | `GBufferDetail` |
| A.Coat | A | `GBufferCoat` |

它们都在 **GBuffer 阶段、同一个 GBuffer 渲染目标中**执行，共享原物体的 Mesh、变换和骨骼姿态。这里的“副本”只是绘制记录，不必复制真实场景物体或材质。

**但需要同时调整引擎的 GBuffer 提交逻辑。** 不能继续对这些记录统一强制 `"GBuffer"`，否则指定的 Technique 仍会被覆盖。新的选择规则应是：

```text
有 RenderPasses
    → 展开该阶段的绘制记录
    → 每条记录使用自己的 GBufferTechnique

没有 RenderPasses
    → 沿用旧行为，使用名为 GBuffer 的 Technique
```

每条记录只执行指定的 Technique，不再递归展开整份 `RenderPasses`。切换记录时重新应用对应状态，阶段开始时清理 GBuffer 一次，记录之间保留已有内容。

还有一个必须明确的语义：**多次绘制 GBuffer，不代表结果自动累加。** 后一个 Pass 可能覆盖前一个 Pass，或被深度测试拒绝。因此，各 Pass 必须明确深度规则、写入内容，并符合后续 Lighting 的解码约定。多层半透明毛发的累积仍需要另行设计。

所以，你提出的 `GBufferTechnique` 映射可以解决**同一物体在同一个 GBuffer 阶段，用多个不同 Technique 绘制**的问题。

---

## 4. 用户

大概懂了，所以可以这样设计：
如果j3md没有定义RenderPasses{}结构，就是不启用物体multpass，如果j3md定义了RenderPasses{}引擎就会自动创建物体副本和材质副本，并配置对应渲染状态，然后在对应的FrameGraphPass阶段调用绘制，对吧？

---

## 5. 助手

**整体流程对，不过内部应创建“绘制记录”，共用原物体和材质数据。**

具体规则是：

- **没有 `RenderPasses {}`**：沿用当前渲染流程。现有逐灯 `MultiPass`、阴影等功能仍然保留，只是不启用新增的声明式物体多 Pass。
- **有 `RenderPasses {}`**：引擎解析成 Pass 计划，为每项生成绘制记录。各记录共享原 Geometry、Mesh、变换、骨骼姿态和公共材质参数，分别保存 Technique、渲染状态、局部参数、队列和重复次数。
- **执行时**：对应的 FrameGraph 阶段消费这些记录，应用各自的 Technique／状态后绘制。无需为每个物体、每层毛发新建 FrameGraphPass。

可以这样理解：

```text
一个场景物体
    ├─ Base 绘制记录   → GBuffer 阶段
    ├─ Detail 绘制记录 → GBuffer 阶段
    └─ Shell 绘制记录  → 透明阶段，重复 N 次
```

使用效果类似“渲染副本”，但不复制场景节点、Control 和整份材质，也能避免参数和动画同步问题。这就是建议采用的方案，目前仍处于设计阶段。

---

## 6. 用户

从这里开始，把后面的对话内容完整原封不动记录到multpass.md，然后加入计划列表中，以便后续告诉我推进该工作
