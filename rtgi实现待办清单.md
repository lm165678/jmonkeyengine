你的理解整体方向是对的。硬件光线追踪需要维护一套用于加速射线查询的场景数据，然后在 Shader 中对命中点进行着色。

不过，**Vulkan 和 DXR 是两套独立的光追 API，底层可以使用相同的 GPU 硬件加速单元。**

## 一、Vulkan 使用什么加速光线追踪？

你说的 `DXScene`，应该是 DXR 中经常看到的这种声明。

```hlsl
RaytracingAccelerationStructure Scene : register(t0);
```

在 Vulkan GLSL 中对应的是：

```glsl
layout(set = 0, binding = 0)
uniform accelerationStructureEXT Scene;
```

两者都使用加速结构（Acceleration Structure，AS），通常采用 BVH 层次包围盒结构，具体内部布局由驱动决定。

| 功能 | DXR | Vulkan |
|---|---|---|
| 加速结构 | RaytracingAccelerationStructure | VkAccelerationStructureKHR |
| 光追管线 | DXR Pipeline | VK_KHR_ray_tracing_pipeline |
| 内联光追 | RayQuery | VK_KHR_ray_query |
| 射线追踪 | TraceRay | traceRayEXT |
| 硬件加速 | RT Core 等 | RT Core 等 |

参考 [Vulkan 官方光追指南](https://docs.vulkan.org/guide/latest/extensions/ray_tracing.html)、[微软 DXR 加速结构](https://learn.microsoft.com/en-us/windows/win32/direct3d12/raytracingaccelerationstructure)。

## 二、光追场景如何组织？

主要分为两层。

### BLAS（底层加速结构）

负责单个模型或一组几何体的三角形加速查询。

例如你的 JME 模型资产：

```text
Tank.j3o
 ├── Mesh
 ├── Material
 ├── LOD
 ├── SDF
 ├── Surface Cache
 └── BLAS（运行时构建或加载兼容缓存）
```

同一个模型的多个实例可以共享一份 BLAS。

### TLAS（顶层加速结构）

负责整个光追场景的实例管理。

```text
TLAS
 ├── Instance 0 ── Transform ── Tank BLAS
 ├── Instance 1 ── Transform ── Tank BLAS
 ├── Instance 2 ── Transform ── Tree BLAS
 ├── Instance 3 ── Transform ── Tree BLAS
 ├── Instance 4 ── Transform ── Boat BLAS
 └── ...
```

假设场景中有 10 万棵完全相同的树，全部参与光追，那么可以只创建：

- 1 份 Tree BLAS
- 10 万条实例记录
- 1 份 TLAS

这和你现在开发的 GPUScene 实例管理思路非常契合。

参考 [Vulkan 官方 BLAS/TLAS 教程](https://docs.vulkan.org/tutorial/latest/courses/18_Ray_tracing/02_Acceleration_structures.html)。

## 三、大世界需要提前烘焙整个光追场景吗？

**我建议采用离线准备模型数据、运行时分区域构建和维护加速结构的方式。**

| 数据 | 离线处理 | 运行时处理 |
|---|---|---|
| Mesh | 保存 | 加载 |
| RayTracing LOD | 生成 | 按需加载 |
| Material | 保存 | 建立 GPU 材质索引 |
| 静态 BLAS | 可选缓存 | 首次加载时构建、复用 |
| 动态刚体 BLAS | 可复用 | 通常无需更新 |
| 蒙皮 BLAS | 保存基础几何 | 变形后更新或重建 |
| TLAS | 通常无需烘焙 | 动态构建和更新 |

Vulkan 确实支持加速结构序列化，但存在设备和驱动兼容性问题，需要通过 `vkGetDeviceAccelerationStructureCompatibilityKHR` 检查。

因此不建议把某台电脑生成的 BLAS 作为跨平台 J3O 的唯一光追数据。[Vulkan 序列化兼容性检查](https://docs.vulkan.org/refpages/latest/refpages/source/vkGetDeviceAccelerationStructureCompatibilityKHR.html)

### 大世界流送

建议围绕相机以及活跃 GI 探针区域进行流送。

```text
┌────────────── 大世界 ───────────────┐
│                                      │
│     ┌──── 光追资源预加载区域 ────┐    │
│     │                            │    │
│     │   ┌── TLAS 活跃区域 ──┐    │    │
│     │   │                   │    │    │
│     │   │     Camera        │    │    │
│     │   │     DDGI          │    │    │
│     │   │                   │    │    │
│     │   └───────────────────┘    │    │
│     └────────────────────────────┘    │
└──────────────────────────────────────┘
```

需要注意，**光追场景不能直接复用 GPUScene 经过相机视锥剔除和 Hi-Z 剔除后的可见实例列表。**

因为相机背后的物体也可能产生阴影、间接光照和反射。

对于移动物体：

- 汽车移动、旋转、缩放，更新 TLAS 实例变换即可。
- 树木随风变形，需要考虑更新 BLAS 或使用简化代理。
- 骨骼动画角色，需要根据蒙皮后的顶点更新或重建 BLAS。
- 静态建筑，只需构建一次 BLAS，驻留期间反复使用。

## 四、射线命中后如何计算 Irradiance？

这里需要区分两个概念。

- **Radiance（辐亮度）**，描述某个方向传来的光。
- **Irradiance（辐照度）**，描述表面接收到的半球方向光照积分。

以硬件光追 DDGI 为例，完整流程如下。

```text
DDGI Probe
    │
    ├── 发射多条 Ray
    │
    ▼
TLAS + BLAS 硬件查询
    │
    ├── Miss
    │     └── 采样天空环境 Radiance
    │
    └── Hit
          ├── Instance ID
          ├── Primitive ID
          ├── Barycentric
          ├── Hit Distance
          │
          ▼
      获取表面属性
          ├── WorldPosition
          ├── Normal
          ├── Albedo
          ├── Metallic
          └── Emissive
          │
          ▼
      计算直接光照
          ├── DirectionalLight
          ├── PointLight
          ├── SpotLight
          └── Shadow Ray
          │
          ▼
      可选采样上一帧 GI
          │
          ▼
      返回 Radiance + Distance
          │
          ▼
      Probe Irradiance Integration
          │
          ▼
      Irradiance Atlas + Distance Atlas
```

以简化的漫反射模型为例，命中点返回给探针的辐亮度可以这样计算：

```glsl
vec3 outgoingRadiance =
    emissive +
    diffuseAlbedo / PI *
    (directIrradiance + indirectIrradiance);
```

之后再将探针所有方向收集到的 Radiance 进行余弦加权积分，得到不同法线方向对应的 Irradiance。

同时保存命中距离的一阶矩和二阶矩，用于后续探针可见性判断，减少漏光。

这也是 NVIDIA RTXGI DDGI 的主要工作流程。

参考 [RTXGI DDGI 集成文档](https://github.com/NVIDIAGameWorks/RTXGI-DDGI/blob/main/docs/Integration.md) 和 [ProbeBlendingCS.hlsl](https://github.com/NVIDIAGameWorks/RTXGI-DDGI/blob/main/rtxgi-sdk/shaders/ddgi/ProbeBlendingCS.hlsl)。

## 五、一定需要独立的 RTShader 管线吗？

不一定。Vulkan 有两种实现方式。

| 功能 | Ray Tracing Pipeline | Ray Query |
|---|---|---|
| RayGen Shader | 需要 | 无需 |
| ClosestHit Shader | 支持 | 在调用方处理命中 |
| Miss Shader | 支持 | 在调用方处理未命中 |
| Shader Binding Table | 需要 | 无需 |
| Compute Shader 内直接追踪 | 无法直接调用 traceRayEXT | 支持 |
| 接入现有计算管线 | 较复杂 | 较简单 |

**对于目前的 JME，我更推荐先实现 Ray Query。**

可以直接在现有 Compute Shader 中使用硬件光追。

```glsl
rayQueryEXT query;

rayQueryInitializeEXT(
    query,
    Scene,
    gl_RayFlagsOpaqueEXT,
    0xFF,
    origin,
    0.01,
    direction,
    maxDistance
);

while (rayQueryProceedEXT(query)) {
}

if (rayQueryGetIntersectionTypeEXT(query, true)
        == gl_RayQueryCommittedIntersectionTriangleEXT) {

    float distance =
        rayQueryGetIntersectionTEXT(query, true);

    uint instanceId =
        rayQueryGetIntersectionInstanceCustomIndexEXT(
            query, true);

    uint primitiveId =
        rayQueryGetIntersectionPrimitiveIndexEXT(
            query, true);

    // Fetch material and evaluate lighting.
}
```

上面是针对不透明几何的简化示例。植被、镂空材质还需要在候选命中阶段进行 Alpha Test。

## 六、以后 JME 的 SDFGI 和硬件光追能否共用一套架构？

我认为应该这样设计，这也是目前开发 SDFGI 时值得提前考虑的地方。

```text
                    GPUScene
                       │
          ┌────────────┴────────────┐
          │                         │
    Software Ray Tracing     Hardware Ray Tracing
          │                         │
     Global SDF                TLAS / BLAS
     Mesh SDF                  Ray Query
     Surface Cache             Triangle Hit
          │                         │
          └────────────┬────────────┘
                       │
                 Ray Hit Result
                       │
                Surface Evaluation
                       │
                Lighting Evaluation
                       │
                  GI Integration
                       │
              Irradiance / Visibility
```

两种方案可以共享以下功能：

- GPUScene 实例管理及资源流送
- 材质资源表
- 光源管理
- GI 探针布局和级联
- 探针更新预算
- 辐照度积分
- 历史帧累积
- 漏光处理
- GI 调试可视化

主要区别在射线求交和命中点表面属性获取。

| 功能 | SDF 光追 | 硬件光追 |
|---|---|---|
| 加速结构 | Global SDF / Mesh SDF | TLAS / BLAS |
| 求交方式 | Sphere Tracing | 硬件遍历与三角形求交 |
| 命中精度 | 受体素分辨率影响 | 可精确到三角形 |
| 表面属性 | Surface Cache | 原始网格及材质，或 Surface Cache |
| 骨骼动画 | 较难处理 | 可以更新 BLAS |
| 硬件要求 | 相对较低 | 需要相应 RT 扩展支持 |

甚至硬件光追也可以继续使用你之前开发的 Surface Cache，避免每条 GI 射线都执行完整的材质和光照计算。

**所以我建议当前 JME 的 SDFGI 继续开发，同时把射线求交与 GI 光照积分解耦。** 等 Vulkan 后端具备硬件光追能力后，就可以新增 Hardware Ray Tracing 路径，保留现有 SDF 软件光追路径，并复用上层 GI 系统。
