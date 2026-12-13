# PSO 清单使用指南

**游戏只想手动预热时，保持加载开启，清空启动清单。** 如果希望先加载公共管线，再按场景预热，就把启动清单填为 `Global`，进入场景前调用 `preloadPSOList("Scenes/Scene6")`。

目前 Vulkan 后端支持项目配置、开发采集、启动预热、手动预热、分批预热和清单释放。游戏决定何时请求和释放场景清单。`loadModel("Scenes/TestScene6.j3o")` 本身不会触发预热，大世界流送也还没有自动接入。后续工作见[根目录待办](../代办.md)。

## SDK 项目设置

在 J2SE 游戏项目中右键项目，打开 **Properties → Build → Pipeline State Objects (PSO)**。中文界面的路径为 **项目属性 → 构建 → 管线状态对象 (PSO)**。保存后重启游戏，选择 Vulkan。设置作用于游戏启动时创建的设备，不会更改编辑器预览。

下表假设已关闭开发采集，Java 和 JVM 参数没有覆盖项目配置。

| 目标 | Enable pipeline loading in the game | Startup lists | 游戏启动及后续行为 |
| --- | --- | --- | --- |
| 恢复默认 | 取消勾选 | 留空 | 不启用 PSO 管理器，管线按需创建 |
| 仅手动预热 | 勾选 | 留空 | 初始化加载服务和本机驱动缓存，等游戏代码指定清单 |
| 公共和场景分开 | 勾选 | `Global` | 创建设备时预热公共管线，进入场景前再手动加载场景清单 |
| 一次预热多份 | 勾选 | `Global,Scenes/Scene6` | 创建设备时依次同步预热两份清单，之后仍可手动加载其他清单 |

启动清单使用英文逗号分隔。清单 ID 是相对于 PSO 目录的名称，区分大小写，可省略 `.psolist`。例如 `Scenes/Scene6` 对应 `PSO/Scenes/Scene6.psolist`。请用正斜杠，避免绝对路径、盘符、空路径段和 `..`。

## 先采集，再发布

1. 勾选 **Collect Vulkan pipelines during development**，在 **Collection list** 填一个 ID，例如 `MyGame`。首次采集建议关闭加载。开发采集期间，项目配置里的启动清单会被跳过。
2. 用 Vulkan 运行游戏，实际走过所需场景、渲染路径和特效，正常退出。只有运行中遇到且支持登记的管线才会被收集。ID 不会筛选场景，可以用 `MyGame` 收集多个关卡。
3. 需要分开管理时，分别采集 `Global`、`Scenes/Scene6` 等清单。每次只采集一份。再次保存同一 ID 会替换该清单，不会自动追加上次结果。一次运行中切换目标时，在设备线程的两个 Pass 之间先调用 `finishCollection()`，成功后再调用 `beginCollection("Scenes/Scene6")`。保存失败会抛出 `IOException`，可重试。要放弃尚未保存的采集，调用 `cancelCollection()`。
4. 发布前关闭开发采集，按上表选择加载方式。打包后保持 `PSO/` 位于游戏资源 JAR 的根目录。仅分发自己信任的清单和描述，描述中包含展开后的着色器源码。

以资源目录为 `assets` 的项目为例，分开采集两份清单后，文件位置如下。

```text
项目目录/
├── .jme-pso.dev.properties        开发机本地配置，不随游戏发布
└── assets/
    └── PSO/
        ├── project.properties     发布设置
        ├── Global.psolist
        ├── Scenes/
        │   └── Scene6.psolist
        └── objects/
            └── <内容摘要>.pso     多份清单可共享的管线描述
```

SDK 会写入项目设置。以下是混合预热时的 `PSO/project.properties` 示例。

```properties
load=true
preload=Global
```

只手动预热时保留 `load=true`，移除 `preload` 或留空。开发文件位于解包资源目录旁，只在开发环境指定 `collect=清单ID`。打包后的项目配置不能启动采集。

目标机器根据描述创建自己的原生管线。Vulkan 驱动缓存默认保存在 `~/.jme3/vulkan-pso`，独立于游戏资源。无需另开“原生编译”开关，也不要随游戏分发本机驱动缓存。预热把创建工作提前到加载阶段，仍可能产生着色器编译耗时。

## 纯 Java 配置

在 `app.start()` 前设置。使用 SDK 项目配置时，可省略对应的 PSO setter。

1. 选择 Vulkan 后端。外部目录可指定 `settings.setPsoDirectory("PSO")`。使用 SDK 项目资源或资源 JAR 时省略此项。
2. 开发时用 `settings.setPsoCollection("Scenes/Scene6")` 指定采集目标。
3. 发布时关闭采集，设置 `settings.setPsoLoadEnabled(true)`。仅手动预热用 `settings.setPsoPreload("")`，混合预热用 `settings.setPsoPreload("Global")`。
4. 调用 `app.setSettings(settings)`，再调用 `app.start()`。

每个选项按 `AppSettings` 显式值、对应的 `-Djme.rgi.pso.*` 参数、项目配置、默认值的顺序解析。可以在启动前用 `settings.getPsoSettings()` 查看解析结果。显示设置对话框不会保存这些选项。

- 显式指定非空 `setPsoPreload(...)` 也会启用服务。要强制全部关闭，同时调用 `setPsoCollection("")`、`setPsoLoadEnabled(false)` 和 `setPsoPreload("")`，再重启游戏。
- 省略 `setPsoDirectory` 时优先读取项目资源，找不到项目标记时使用相对目录 `PSO`。显式传入空的清单目录会禁用 PSO 管理。`setPsoCacheDirectory("")` 则只关闭本机驱动缓存的磁盘读写。
- 启用 `setPsoDiagnostics(true)` 可在设备退出时查看预热和接管统计。正式测帧率时关闭诊断。驱动内部的缓存命中与引擎接管已预热对象是不同的指标。

## 公共清单自动加载，场景清单手动加载

假设启动时已经加载 `Global`。示例适用于 Vulkan 默认的直接执行模式，在设备所属线程、录制作用域和 RenderPass 之外调用。工作线程可以决定需要哪些 ID，实际预热、释放和统计读取都要交给设备线程。

1. 在加载界面确认渲染器是 `RGIRenderer`，通过 `((RGIRenderer) renderer).getRGI().RGIGetPSOManager()` 获取管理器。管理器为空或正在采集时，跳过手动预热。
2. 进入场景前调用 `manager.preloadPSOList("Scenes/Scene6")`，处理 `IOException`。缺少清单时仍可正常加载场景，管线按需创建。
3. 按原流程加载并显示 `Scenes/TestScene6.j3o`。不要立刻释放，尚未接管的预热对象可能被回收。
4. 离开场景或取消加载时调用 `manager.releasePSOList("Scenes/Scene6")`，保留 `Global`。设备负责关闭管理器，游戏无需手动关闭。重建设备后重新获取管理器。

### 大清单分批预热

同步的 `preloadPSOList(id)` 会处理该设备**所有已排队清单**的待办项，返回本次成功新增的准备数量。返回 0 可能表示已经准备完毕。若要限制单次工作量，使用下列调用代替同步预热。示例中的 `manager` 为可用且未在采集的管理器。

1. 区域请求到达时调用一次 `manager.queuePSOList("World/Tile_10_20")`，处理 `IOException`。
2. 加载阶段在 `manager.pendingCount() > 0` 时每次调用 `manager.preparePending(8)`，队列为空后停止调度。
3. 卸载或取消时调用 `manager.releasePSOList("World/Tile_10_20")`。这里是接口使用示意，具体区域调度仍待开发。

- `queuePSOList` 会同步读取清单。分批接口限制尝试的条目数，不保证耗时上限，也不会自动创建后台线程。预算生效期间避免穿插同步预热。
- 同一 ID 重复加载不会叠加引用；后续请求会检查已准备对象是否仍可用。多个区域共用**同一 ID** 时，上层在最后一个使用者退出后再释放。**不同 ID** 中的相同 PSO 由管理器共享，释放一份清单不会移除另一份仍需要的条目。
- `releasePSOList` 会取消不再被引用的排队项。默认立即清理无人引用、尚未交接的预热对象。启动前设置 `setPsoIdleEntries(32)` 可按最近释放顺序保留最多 32 个空闲条目。已经交给渲染器的管线沿用正常资源生命周期。
- 缺失或损坏的启动清单会记录警告并跳过。显式加载清单时处理 `IOException`，非法 ID 可能引发 `IllegalArgumentException`。单条描述不可用时按需创建。可用 `failureCount()` 检查累计失败数，`pendingCount() == 0` 只表示队列已处理完。

## 示例与验证

在支持 Vulkan 图形和计算的设备上，从引擎根目录运行 `./gradlew :jme3-examples:rgiVulkanPSOSmoke`。该示例覆盖开发采集、显式预热、资源 JAR 自动预热、图形读回和计算结果。它不验证 SDK 界面，也不包含大世界流送。

- [可运行示例 TestRGIPSO](../jme3-examples/src/main/java/jme3test/renderer/TestRGIPSO.java)
- [AppSettings 及默认值](../jme3-core/src/main/java/com/jme3/system/AppSettings.java) · [配置解析](../jme3-core/src/main/java/com/jme3/renderer/rgi/pso/RGIPSOSettings.java) · [清单管理器](../jme3-core/src/main/java/com/jme3/renderer/rgi/pso/RGIPSOManager.java)
- [Vulkan 接入与原生缓存限制](../jme3-vulkan/README.md#pipeline-collection-and-preloading) · [实机验证范围和结果](validation/2026-12-13-vulkan-pso.md)
