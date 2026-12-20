你找到的这篇 [Wavelet Point-Based Global Illumination（2015）](https://perso.telecom-paristech.fr/boubek/papers/WPBGI/) 很值得研究，尤其是你现在正在考虑的 SDFGI、Surface Cache 和动态全局光照。

**PBGI 的核心思想是将场景表面离散成大量携带光照信息的点，通过这些点来计算间接光照。** 这种思路与现代游戏引擎中的 Surfel GI 有很强的关联。

先回答你关心的几个问题。

| 特性 | 传统 PBGI | Wavelet PBGI |
|---|---|---|
| 动态相机 | 支持 | 支持 |
| 动态光源 | 支持，需要更新光照缓存 | 支持，更新成本更高 |
| 动态刚体 | 支持，需要更新空间结构及光照 | 支持 |
| 骨骼动画 | 理论支持，需要更新表面采样 | 理论支持，成本较高 |
| 多次光照反弹 | 支持 | 支持 |
| 漫反射 GI | 支持 | 支持 |
| 高光间接反射 | 有限 | 支持 |
| 折射、焦散 | 能力有限 | 支持 |
| 需要 Lightmap UV | 不需要 | 不需要 |
| 需要预计算 | 需要构建缓存 | 需要构建小波辐射缓存 |
| 原论文适合游戏实时运行 | 否 | 否 |

这里的动态支持指算法能够处理变化后的场景，原论文没有提供满足游戏帧预算的完整动态更新方案。

## 一、PBGI 的基本原理

PBGI 全称为 Point-Based Global Illumination，最早广泛应用于 Pixar 等电影制作流程。

假设场景中有一个房间、一面红色墙壁、一个白色球体和一个太阳光。

### 第一步，将模型表面离散化

将场景中所有模型的三角形表面采样为大量小圆盘，也就是 Surfel（Surface Element）。

```text
原始场景网格                   Surfel 表示

┌─────────────────┐          · · · · · · · · ·
│                 │          ·               ·
│       ◯         │    →     ·      ···      ·
│                 │          ·     ·   ·     ·
│                 │          ·      ···      ·
└─────────────────┘          · · · · · · · · ·
```

每个 Surfel 可以存储以下数据。

```glsl
struct Surfel {
    vec3 position;
    float radius;

    vec3 normal;
    float area;

    vec3 albedo;
    float roughness;

    vec3 emissive;
    vec3 radiance;
};
```

这是面向引擎实现的示意结构，论文中的具体存储格式有所不同。

注意，这些点分布在物体表面，空旷空间中无需布置采样点。

这一点和你现在的 Light Probe Volume 有很大区别。

### 第二步，计算每个 Surfel 的直接光照

对每一个 Surfel 进行直接光照计算，包括光源、阴影和材质响应。

```text
                 DirectionalLight
                        ↘
                         ↘
    红色墙壁               ↘
    ● ● ● ● ● ● ● ● ● ● ●
    ●
    ●
    ●          白色球体
    ●             ◯
    ●
    ● ● ● ● ● ● ● ● ● ● ●
```

假设红色墙壁被太阳照亮，那么墙壁上的 Surfel 就会获得红色的出射辐射亮度。

这些 Surfel 随后可以看作大量微小的二次光源。

漫反射情况下可以简化为：

\[
L_o=L_e+\frac{\rho}{\pi}E_{direct}
\]

### 第三步，构建空间层次结构

假设场景中有 500 万个 Surfel，每个像素都遍历 500 万个点，显然无法接受。

因此 PBGI 会构建 Octree、Bounding Sphere Hierarchy 等空间层次结构。

```text
                    Root
                   /    \
                  /      \
              Cluster A  Cluster B
               /    \      /    \
             A1     A2    B1     B2
             / \    / \   / \    / \
            ●   ●  ●   ● ●   ●  ●   ●
```

父节点存储子节点的聚合信息，例如：

- 平均位置
- 平均法线
- 包围球半径
- 聚合的方向性辐射亮度

计算某个接收点的 GI 时，可以根据空间距离、立体角和重要性选择不同层级。

```text
近处    使用原始 Surfel
中距离  使用小规模 Cluster
远距离  使用大规模 Cluster
```

这实际上是对光照信息进行层次化 LOD。

[作者对 PBGI 基本原理的说明](https://perso.telecom-paristech.fr/boubek/PBGI/)

### 第四步，使用 Microbuffer 解决遮挡问题

这是传统 PBGI 中最重要的部分。

假设现在要计算白色球体表面某个像素的间接光照。

在该像素对应的世界空间位置，创建一个非常小的局部半球方向缓冲区。

```text
                 Microbuffer
              ╭──────────────╮
            ╱  ●   ●  ●   ●   ╲
           /                   \
          /                     \
         └────────── P ──────────┘
                     ↑
                   Normal
```

将周围选中的 Surfel 或 Cluster 投影到这个局部缓冲区中。

Microbuffer 保存：

- Depth
- Radiance
- Coverage 等信息

通过类似 Z-Buffer 的深度测试，解决哪些 Surfel 对当前接收点可见。

然后对 Microbuffer 中的入射光进行积分，得到间接光照。

例如：

```glsl
vec3 indirect = vec3(0.0);

for (int i = 0; i < sampleCount; i++) {
    vec3 L = directions[i];
    vec3 Li = microbuffer[i].radiance;

    float NoL = max(dot(N, L), 0.0);

    indirect += Li * NoL * solidAngle[i];
}

indirect *= albedo / PI;
```

这样就可以产生：

- Color Bleeding，颜色渗透
- Indirect Shadow，间接阴影
- Ambient Occlusion，环境遮蔽
- Diffuse GI，漫反射全局光照

它还可以获取屏幕之外的光照信息，因为 Surfel 来自整个场景。

## 二、Wavelet PBGI 改进了什么？

传统 PBGI 有一个明显的局限性。

对于漫反射墙壁，向不同方向反射的辐射亮度基本一致，用一个 RGB 或低阶 SH 就可以近似表达。

但对于金属、玻璃、光滑地板，出射光具有非常强的方向性。

```text
漫反射表面                   光滑金属表面

    ↖ ↑ ↗                         ↗
   ←  ●  →                       ↗
   ───────                   ───●────
```

低阶 SH 很难表达这种尖锐且集中的光照分布。

Wavelet PBGI 为此引入了三个主要改进。

### 1. 使用 Haar Wavelet 存储方向性光照

论文对每个表面采样点构建一个方向性辐射分布，通常使用六面、每面 32×32 的 Cubemap 进行采样。

```text
Surfel
   │
   ├── Position
   ├── Normal
   ├── Radius
   └── Directional Radiance
             │
          Cubemap
             │
        Haar Wavelet
             │
       稀疏小波系数
```

小波可以保留局部高频信息，同时压缩变化平缓的区域。

| 表达方式 | 低频漫反射 | 高频高光 | 存储成本 |
|---|---|---|---|
| RGB | 好 | 差 | 极低 |
| SH L2 | 很好 | 较差 | 低 |
| Cubemap | 很好 | 好 | 很高 |
| Haar Wavelet | 很好 | 好 | 取决于压缩率 |

论文还对空间层次结构中的父子节点进行小波差分编码，进一步压缩内存。

### 2. 自适应 Microbuffer

普通漫反射区域可以用较低的方向采样分辨率。

对于高光、焦散等高频区域，动态细分 Microbuffer，提高局部方向分辨率。

### 3. 支持多次非漫反射光照反弹

每个 Surfel 既可以作为光照发送者，也可以作为接收者。

```text
Direct Light
     ↓
Surfel Radiance 0
     ↓
Indirect Bounce 1
     ↓
Surfel Radiance 1
     ↓
Indirect Bounce 2
     ↓
Surfel Radiance 2
     ↓
Final Rendering
```

因此能够表现玻璃折射、金属间接反射、焦散等效果。

[Wavelet PBGI 原论文，第 3 节](https://diglib.eg.org/server/api/core/bitstreams/501c320d-1c33-446c-9e15-2d00b46274cb/content)

## 三、需要预计算哪些数据？

如果将这种技术引入你的 JME，我建议把资产数据和运行时光照数据分离。

| 数据 | 离线生成 | 运行时更新 |
|---|---|---|
| Surfel 局部坐标 | 是 | 实例变换 |
| Surfel 法线 | 是 | 实例变换 |
| Surfel 半径、面积 | 是 | 缩放时更新 |
| Albedo、Emissive | 可以 | 材质变化时 |
| 模型局部空间层次结构 | 可以 | 刚体可复用 |
| 世界空间层次结构 | 可选 | 动态维护 |
| Direct Radiance | 可选 | 光源、遮挡变化时 |
| Indirect Radiance | 可选 | 持续更新 |
| Wavelet 光照系数 | 可选 | 辐射亮度变化时 |
| Microbuffer | 否 | 接收点求值时 |

例如模型资产可以设计为：

```text
Tree.j3o
├── Mesh
├── Material
├── SDF
├── SurfaceCache
└── SurfelData
    ├── Positions
    ├── Normals
    ├── Radius
    ├── MaterialAttributes
    └── LocalHierarchy
```

同一个模型实例化 1000 次，可以共享局部 Surfel 数据。

不过每个实例所处的光照环境不同，因此各自的世界空间辐射缓存通常需要独立维护。

**如果目标是动态 GI，完全可以只离线生成几何和材质信息，将光照计算留在运行时。** 这属于面向实时引擎的改造方案。

## 四、动态光源和动态物体如何处理？

### 1. 动态光源

可以支持。

例如太阳方向改变时：

```text
DirectionalLight 方向变化
           ↓
更新 ShadowMap
           ↓
更新受影响 Surfel 的直接光照
           ↓
更新层次结构中的聚合光照
           ↓
重新传播间接光照
```

几何采样点无需重新生成。

不过太阳光变化可能影响整个场景，因此需要考虑分帧更新和时间累积。

### 2. 动态刚体

例如一辆汽车移动。

```text
Local Surfel Position
         ↓
    World Matrix
         ↓
World Surfel Position
         ↓
 更新空间索引及光照
```

模型自身的局部 Surfel 可以一直复用。

需要更新的还有汽车原位置和新位置附近的遮挡及间接光照。

### 3. 骨骼动画

也可以支持。

为 Surfel 额外存储：

```glsl
uvec4 boneIndices;
vec4 boneWeights;
```

然后通过 Compute Shader 对 Surfel 进行蒙皮。

不过对于游戏引擎，我建议初期让骨骼角色只接收 GI，后续再考虑让其参与完整的动态光照反弹。

### 4. 动态相机

相机移动时，世界空间中的光照缓存通常可以继续使用。

需要重新计算当前可见像素的 Microbuffer 和最终光照积分。

这也是 PBGI 相比纯屏幕空间 GI 的一个优势。

## 五、这篇论文的性能如何？

需要特别注意，**这篇论文针对的是影视离线渲染。**

作者使用 Mitsuba Renderer，在 2.67GHz 的八核 i7 上进行测试。

原论文 Table 2 给出的部分数据如下。

| 场景 | Surfel 数量 | 内存 | 预处理时间 | 总渲染时间 |
|---|---:|---:|---:|---:|
| Ring | 500 万 | 5.98 GB | 3.22 分钟 | 1.20 小时 |
| Corner | 800 万 | 6.62 GB | 3.05 分钟 | 1.63 小时 |
| Bunny | 400 万 | 5.68 GB | 12.28 分钟 | 1.04 小时 |
| Kitchen | 500 万 | 5.26 GB | 6.57 分钟 | 3.77 小时 |
| Torus | 100 万 | 6.53 GB | 201.61 分钟 | 4.37 小时 |

来源：[原论文 Table 2](https://perso.telecom-paristech.fr/boubek/papers/WPBGI/WPBGI_lowres.pdf)

这些结果来自 2015 年的 CPU 实现，不能直接推算现代 GPU 性能。但完整算法的存储和计算规模依然很大，尤其是每个接收点独立构建 Microbuffer。

## 六、更值得你参考的实时版本——EA 的 GIBS

我更推荐你研究这一篇：

**[Global Illumination Based on Surfels（GIBS）— EA Frostbite，SIGGRAPH 2021](https://www.ea.com/seed/news/siggraph21-global-illumination-surfels)**

它与 PBGI 共享表面离散化及光照缓存思想，针对游戏实时运行进行了设计。

官方明确提到：

- 实时漫反射全局光照。
- 无需离线预计算。
- 无需特殊 UV。
- 无需特殊网格。
- 支持动态环境。
- 支持大规模场景。
- 通过时间和空间复用降低计算量。
- 使用硬件光线追踪进行光照查询。

## 七、结合你现在的 JME SDFGI，我建议怎么做？

你现在已有的 SDF、Surface Cache、GPU Scene 等基础设施，很适合探索 **SDF + Surfel GI** 的组合。

可以考虑下面的架构。

```text
                  GPU Scene
                      │
         ┌────────────┴────────────┐
         ↓                         ↓
    Mesh SDF                  Surface Data
         ↓                         ↓
 Global SDF Clipmap          Surfel Cache
         │                         │
         │                  Direct Lighting
         │                         ↓
         └──── SDF Ray March ──────┤
                                   ↓
                          Indirect Lighting
                                   ↓
                          Temporal Accumulation
                                   ↓
                          Final GI Integration
```

其中各部分的职责如下。

| 功能 | 实现 |
|---|---|
| 几何遮挡查询 | Global SDF / Mesh SDF |
| 表面材质查询 | Surface Cache |
| 光照缓存 | Surfel |
| 动态光照注入 | Compute Shader |
| 多次反弹 | Surfel Radiance 迭代更新 |
| 空间索引 | Spatial Hash Grid |
| 大世界管理 | Camera-centered Clipmap |
| 降低更新成本 | 分帧更新、时间累积 |
| 最终 GI | Screen Probe 或屏幕空间计算 |

这是针对你的引擎提出的设计，需要验证 SDF 命中精度、Surfel 查找及漏光问题。

### 和你现有的 DDGI 思路对比

| 特性 | DDGI | Surfel GI |
|---|---|---|
| 采样分布 | 三维空间 | 几何表面 |
| 空旷区域采样开销 | 可能较高 | 较低 |
| 室内复杂几何 | 依赖探针密度与可见性 | 更贴合表面 |
| 小物体光照贡献 | 容易遗漏 | 可以独立采样 |
| 漏光控制 | 依赖可见性矩和探针重定位 | 依赖几何查询和缓存重建 |
| 数据管理 | 规则网格较简单 | 动态管理较复杂 |
| 动态场景 | 支持 | 支持 |
| GPU 实现难度 | 中等 | 较高 |

**我的建议是保留目前的 SDFGI 开发方向，同时重点研究 EA 的 GIBS。**

Wavelet PBGI 最值得借鉴的是层次化表面光照缓存、方向性辐射表达和自适应采样。第一版实时 GI 可以先用 RGB 或低阶 SH 存储 Surfel 辐射亮度，等漫反射 GI 达到稳定的质量和性能后，再考虑 Wavelet 对高频间接反射的改善。
