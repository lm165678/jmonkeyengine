# GPU 完成状态与资源退休基础

本页描述公开的 `RGIGpuCompletion` 和 OpenGL 完成状态辅助实现。
它补充“GPU 是否已经完成某次提交”的契约，不等于应用双线程已经完成，
也没有直接替换现有资源销毁中的等待。阶段范围见
[RGI 命令执行阶段](RGI_COMMAND_EXECUTION.md)。

## CPU 完成与 GPU 完成

`RGICommandExecutor.Batch` 的 SUCCEEDED 只表示 CPU 已把命令回放给设备，
此时 GPU 可能还在处理。命令列表的 CPU 存储可回收，
但不能因此覆盖 GPU 仍在使用的上传区、顶点/索引缓冲或帧槽资源。

`RGIGpuCompletion` 仅包含三个可跨线程读取的方法：

| 方法 | 含义 |
| --- | --- |
| `getStatus()` | 缓存的 PENDING、SUCCEEDED 或 FAILED；不会查询 native |
| `getFailure()` | 观察到 FAILED 后可读的原因；其他状态返回 null |
| `getSequence()` | 当前设备代内的逻辑提交序号，不是 native ID |

状态只能从 PENDING 变为 SUCCEEDED 或 FAILED。退休不会重写终态，
token 不会重新绑定另一个提交。PENDING 可能是尚未由设备线程查询的旧值；
不能从它推出 GPU 此刻一定没完成。

FAILED 表示无法证明完成，不表示 GPU 已停止访问资源。
设备失效时必须隔离旧代资源，不能把失败的帧槽当作正常完成后继续复用。

## 设备线程 API

| API | 行为 |
| --- | --- |
| `RGISubmitGpuCompletion()` | 在当前设备队列之前的命令后插入完成点，显式促成提交，不等待 GPU 完成 |
| `RGIPollGpuCompletion(token)` | 不阻塞、不 flush、不提交，推进缓存状态 |
| `RGIWaitGpuCompletion(token, nanos)` | 一次有限等待，范围 0～1,000,000,000 ns；0 与纯 poll 相同 |
| `RGIRetireGpuCompletion(token)` | 退休终态完成点，不等待；PENDING 明确拒绝；原生 fence 可由有界提交池保留复用 |

这些 API 默认明确抛出 UnsupportedOperationException。
普通直接渲染不会自动请求这些 token。Vulkan 现已通过实际提交 fence 支持这组 API，
不会调用 queue-wait-idle 后返回一个伪装成异步的 token。
Vulkan 使用三个命令池／缓冲／fence 槽位；复用槽位前等待该槽位自己的 fence。
普通 submit 不等待队列空闲，覆盖 CPU 可见缓冲、同步读回、上传暂存释放和显式销毁仍需安全等待。
完成令牌最多256个，退休后原生 fence 可留在有界池内，旧 token 的结果永久保持不变。
提交失败后隔离整代资源，关闭后重新创建设备；尚未实现完整资源延迟销毁和设备自动恢复。

调用发生在设备所属线程、资源 pass 外。准备线程只读取 token；
不能因为状态已经成功就到准备线程执行 retire。
错误线程、其他设备/其他上下文代和伪造 token 都会明确拒绝。
同一有效代内重复退休无副作用。

OpenGL 提交路径使用已有的 `glFenceSync`，随后明确执行一次
`glClientWaitSync(fence, GL_SYNC_FLUSH_COMMANDS_BIT, 0)` 促成提交。
这是命名为 submit 的显式 flush 点，不能解释成没有驱动开销。

查询固定使用 `glClientWaitSync(fence, 0, 0)`。
有限等待固定使用 flags=0，只有一次 native 调用，无“直到成功”的循环。
TIMEOUT 保持 PENDING；不会标失败，不会调用 glFinish 或 queue-wait-idle。
请求的等待时间不包括操作系统调度等额外墙钟开销。

## 用法

第一步，在设备线程提交完成点。结束本批 pass 后再调用：

```java
// ... 回放本批绘制，结束 pass ...
RGIGpuCompletion completion = device.RGISubmitGpuCompletion();
// 将 completion 安全发布到宿主的帧槽；不把 GLFence/native handle 交给准备线程。
```

第二步，准备线程只查看缓存结果：

```java
switch (completion.getStatus()) {
    case PENDING:
        // 保留该 GPU 帧槽；可以准备其他空闲槽，但不要覆盖本槽 GPU 资源。
        break;
    case SUCCEEDED:
        // 等宿主确认设备线程已完成退休和资源归还，再领取这个槽。
        break;
    case FAILED:
        // 记录 completion.getFailure()，停止复用该失效设备代的资源。
        break;
}
```

第三步，由设备线程按固定预算推进完成状态：

```java
RGIGpuCompletion.Status state = device.RGIPollGpuCompletion(completion);
if (state == RGIGpuCompletion.Status.PENDING) {
    state = device.RGIWaitGpuCompletion(completion, 1_000_000L); // 单次最多等待 1 ms
}
if (state != RGIGpuCompletion.Status.PENDING) {
    device.RGIRetireGpuCompletion(completion);
}
// 尚未完成则返回宿主事件/呈现循环；不要在准备线程调用这些 API 或忙等。
```

第四步，关闭前由宿主排空或进入明确的设备丢失流程。
正常关闭遇到仍 PENDING 的 token 会拒绝，且预检之前不修改已有资源状态。
若已发生 context loss，设备线程必须调用内部 abandon 路径；
它把未完成 token 标为 FAILED，放弃旧 native 标识，不在新上下文删除旧 sync。

## OpenGL 生命周期接入

`OpenGLGpuCompletionTracker` 每个实例对应一个上下文代。
它私有持有已有的 `GLFence`，对外不继承或暴露 `NativeObject`。
sync 不额外注册给 NativeObjectManager，避免双重所有权和重复删除。

默认最多持有 256 个尚未退休 token，成功但未退休的也计数。
辅助实现构造器可设置其他正整数容量。达到上限后拒绝新提交，
不会隐式等待、删除未完成 sync 或无限增长。
这个上限不是应用帧槽预算；实际宿主还需要独立的固定 N 槽调度。

| 内部方法 | 接入约定 |
| --- | --- |
| `checkCanClose()` | 在其他资源 cleanup 开始前预检；PENDING 拒绝，完全不调用 native |
| `close()` | 清理终态 sync；某次删除失败保留映射，可重试，并继续处理其他终态 |
| `failAll(cause)` | 纯 CPU 发布本代未完成 token 的失败；已成功的终态保持成功，拒绝继续提交 |
| `abandon(cause)` | 不调用 GL；失败并放弃本代 native 映射，本实例永久关闭，重建新实例形成新代 |

native 查询报告 WAIT_FAILED 或未知返回值时，未完成 token 均变成 FAILED，
后续提交拒绝。native Java 调用直接抛异常时，先发布失败再传播原始异常。
创建/首次提交失败会回滚未发布的 fence；回滚删除再失败时保留给 close 重试。
查询、提交或删除回调的生命周期重入会被拒绝，纯 token 读操作仍然允许。

## 尚未实现的上层整合

- 单独的完成点接口不自动转交资源引用。公开显式资源新增的可选
  `tryExecuteTrackedResources` 已实现回放前预留 GPU 引用与完成点槽，见
  [GPU 资源所有权交接](RGI_GPU_RESOURCE_HANDOFF.md)。旧 execute 路径不自动启用。
- GPU 帧槽应由宿主持有固定 N 个 completion，只有成功完成并由 owner 退休/归还资源
  的槽才可再次交给 producer。CPU executor 的容量不是这个 GPU 预算。
- 本轮不移除现有资源销毁等待，不改变 Material、PBRLighting、Lightmap、
  Light Probe Volume 或 EnvironmentLight，不添加 shader 修改。
- 设备/窗口线程迁移、完整普通场景 ByPass=false 以及完整 Vulkan 后端仍按原计划推进。

## 验证

`OpenGLGpuCompletionTrackerTest` 的 22 项隔离 CPU 测试通过，
使用 JDK 25、Java 11 编译目标和 JUnit 6.1.3。
fake native 层只允许 fence/wait/delete 三种调用，检查 poll/wait 的 flags 和 timeout，
并覆盖跨线程读状态、generation、失败、容量、清理回滚和重入。

本机日志：
`build/rgi-gpu-completion-check/compile.log`、
`build/rgi-gpu-completion-check/run.log`。
本子任务未运行 Gradle、GPU、SDK 或帧率测试；Drv hook 的统一编译和原生验收由主任务进行。
