# RGI 执行队列基础

本页描述 `RGICommandExecutor` 的 CPU 录制/消费交接，不表示阶段 3 已完成。
它没有切换应用的 `Bypass`，没有迁移 GL/SDL 上下文，没有移动 FrameGraph 回调，
也没有接通整个 Material / Mesh / Shader 旧接口链。
阶段范围和画面、帧率门槛见 [RGI 命令执行阶段](RGI_COMMAND_EXECUTION.md)。

## 线程与容量

创建时必须指定两个线程：准备线程 producer 和设备上下文所属线程 consumer。
同一个线程也可兼任两者，用于开发验证。这个类不创建线程，不接收任意 Java 任务。

| 操作 | 所属线程 | 行为 |
| --- | --- | --- |
| `tryAcquire()` | producer | 取得自动开始录制的 Batch；池满返回 null |
| Batch 的 Draw/Dispatch/资源命令 | producer | 录入私有列表，按现有 list 规则保存参数和上传快照 |
| `submit(batch)` | producer | 自动 seal，按提交顺序入队 |
| `cancel(batch)` | producer | 取消尚未提交的录制；不接受已排队批次 |
| `pumpOnce()` / `pump(n)` | consumer | 在已经所属的上下文中回放，最多消费指定数量 |
| `awaitWork(timeout, unit)` | consumer | 等待入队通知；关闭且空队列或超时返回 false |
| `awaitCompletion(batch, ...)` | producer | 等 CPU 终态，失败/取消也属于终态 |
| `recycle(batch)` | producer | 终态批次归还槽位，旧句柄永久失去录制权限 |
| `close()` | producer | 停止新录制/提交，取消未提交的批次，已提交工作继续排空 |
| `awaitDrained(...)` | producer | 等待队列、执行中和取消回调清空；不等待 GPU |
| `abort(cause)` | consumer | 宿主发现上下文丢失时停止消费并取消排队批次 |
| 状态、失败、数量查询 | 任意线程 | 读取已发布结果 |

默认每个槽位为 64 个初始命令、最多 65,536 条命令和最多 16 MiB 上传数据。
`Limits` 可修改这些值。上传区按需增长、复用，不在构造时分配全部预算。
容量包括“录制中 + 排队 + 执行中 + 已完成但未 recycle”，不会偷偷丢弃旧批次。
间接绘制统计数组不受上传预算约束；这是现有命令列表的限制。

每次成功 acquire 会分配一个 Batch 句柄。命令列表和上传存储跨批复用，
但整个功能不是零分配。Batch 不暴露原始 `RGICommandList`，避免排队后被外部
`discard/begin`。回收后旧 Batch 的状态和失败仍可查询，不会读到新批次的结果。

直接使用 `RGICommandList` 的适配器可在 `begin()` 后保存
`getRecordingStatus()`。该轻量凭据独立于可复用列表，旧批次的执行成功、失败或
取消状态不会被后续 `discard()`/`begin()` 覆盖。首次 begin 前返回 null；未执行
就 discard 的凭据以 EMPTY 表示取消。凭据的 EXECUTED 只证明 CPU 命令执行和
CPU 持有清理完成，GPU 完成仍必须查询 `RGIGpuCompletion`。

## 用法

第一步，在设备线程准备显式资源、上下文和 retention，并将它们安全发布给准备线程。
下面 `device` 的两套接口必须属于同一个设备；传入线程对象不会转移 native context。

```java
RGICommandContext commands = device.RGIGetCommandContext();
RGIResourceRetention retention = device.RGIGetResourceRetention();

RGICommandExecutor executor = new RGICommandExecutor(
        gameThread, rgiThread, commands, device, retention,
        new RGICommandExecutor.Limits(2, 64, 65_536, 4 * 1024 * 1024));
```

第二步，在准备线程使用固定数量在途批次。满池时必须等待并回收自己持有的旧句柄，
然后再取得新批次。不存在阻塞 acquire：因为只能由 producer recycle，
在 acquire 里等 consumer 本身不能使槽位变成可用。

```java
// 本 deque 仅由准备线程访问，跨帧保留。
ArrayDeque<RGICommandExecutor.Batch> pending = new ArrayDeque<>();

// 每次准备一批：
RGICommandExecutor.Batch batch = executor.tryAcquire();
if (batch == null) {
    RGICommandExecutor.Batch oldest = pending.peekFirst();
    if (oldest == null) {
        throw new IllegalStateException("Cancel/recycle an unsubmitted batch first");
    }
    if (!executor.awaitCompletion(oldest, 1, TimeUnit.SECONDS)) {
        throw new IllegalStateException("Consumer timeout; keep the handle for cleanup");
    }
    if (oldest.getState() != RGICommandExecutor.State.SUCCEEDED) {
        // 记录失败/取消原因，按后文恢复流程收尾，不能重试半执行批次。
        throw new IllegalStateException("Batch did not execute successfully",
                oldest.getFailure());
    }
    executor.recycle(oldest);
    pending.removeFirst();
    batch = executor.tryAcquire();
}

try {
    batch.RGISetGraphicsPipeline(pipeline);
    batch.RGISetShaderBindings(bindings);
    batch.RGISetVertexInput(vertexInput);
    batch.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
    executor.submit(batch);
    pending.addLast(batch);
} catch (RuntimeException | Error failure) {
    if (batch.getState() == RGICommandExecutor.State.RECORDING) {
        try {
            executor.cancel(batch);
        } catch (RuntimeException | Error cleanup) {
            if (cleanup != failure) {
                failure.addSuppressed(cleanup);
            }
        } finally {
            executor.recycle(batch);
        }
    }
    throw failure;
}
```

第三步，由既有设备线程在上下文有效时消费。窗口已经有事件循环时，
每次调用 `pump(n)` 即可。专门消费线程空闲时可使用通知等待，不能把这个等待放到
必须及时响应 SDL/窗口事件的线程并无限阻塞。

```java
// 以下代码只能在 rgiThread 且 native context 已 current 时调用。
if (executor.awaitWork(20, TimeUnit.MILLISECONDS)) {
    executor.pump(2);
}
// 返回宿主事件/呈现循环。close 后可在 isDrained() 为 true 时退出消费循环。
```

Draw-only 批次可以在调用者管理的 pass 内执行。包含资源 pass 的批次必须自行
begin/end 配对；`RGISubmitResourceCommands` 和 `RGIWaitResourceCommands`
只有显式录制才会执行。队列不会隐式 submit、wait、swap 或 present。

第四步，在准备线程停止录制，保持 consumer 活着完成排空：

```java
executor.close(); // 取消尚未提交的录制，已提交工作仍需 consumer pump
if (!executor.awaitDrained(1, TimeUnit.SECONDS)) {
    throw new IllegalStateException("Consumer must continue draining");
}
while (!pending.isEmpty()) {
    RGICommandExecutor.Batch finished = pending.removeFirst();
    // 此处应保存 finished.getState()/getFailure()，再回收句柄。
    executor.recycle(finished);
}
executor.throwIfFailed();
// 设备线程按其资源 API 等 GPU 完成、销毁资源，然后销毁上下文。
// 切回 direct/Bypass 模式和窗口生命周期由宿主完成。
```

`isDrained()` 在开放状态下不包含未提交的录制批次；关闭流程应先 `close()`。
`awaitCompletion` 返回 true 只表示 CPU 终态，不能当作 GPU fence 或绘制成功。
零 timeout 只查询，正 timeout 使用 wait/notify，支持中断，时间受线程调度影响。
同线程模式允许直接 pump，但不能阻塞等待只有自己能执行的工作。

## 失败和资源规则

- 回放失败会保存首个异常、标记该批次 FAILED，取消所有后续排队批次。
  释放回调再失败时继续处理其他批次，将后续异常加入原始错误。
- 若能力检查在回放前失败，列表仍处于 SEALED，executor 仍负责 discard 释放 CPU holds。
- producer 仍持有的录制中批次不会被 consumer 越线程 discard。producer 之后必须 cancel
  或 close，再 recycle 所有终态句柄。
- 失败后拒绝新录制、提交和回放。已有部分命令可能已经改变设备状态，
  executor 不自动重试，不自动修复 pass/context。先恢复设备，再创建新的 executor。
- `abort` 用于宿主已发现 context loss；它不打断正在执行的 native 调用，
  不允许在回放回调内递归 abort/pump。
- 创建、readback、destroy 和设备 close 都不在 Batch 的可录制子集中；
  调用会明确拒绝。executor 的 close 也不会替调用者销毁任何 native 资源。
- retention 负责跨线程 CPU 持有和设备资源版本；GPU 在途持有仍属于设备。
  如果显式选择 callerOwned，调用者必须自行保持资源到 GPU 真正完成。
- 同一 buffer 版本被多个批次持有时，旧有 OpenGL provider 不允许录制上传覆盖它。
  队列顺序本身不解决版本冲突；须给上传批次独占版本，或先完成其他批次。
- native 调用和 retention 回调均在队列 monitor 外执行，避免阻塞 producer 录制，
  也避免关闭与资源回调互相等待。
- retain 回调期间，嵌套录制、submit、cancel、close、recycle 和同线程 pump 被明确拒绝。
  这防止一条命令仍在 append 时列表被回调取消，导致新 hold 漏掉释放；查询状态仍允许。
  重入标记在异常路径也会清除，不使用覆盖整个回调的队列锁。

## 验证状态

`RGICommandExecutorTest` 当前 24 个独立 CPU 测试通过，JDK 25 编译目标 Java 11，
使用 JUnit 6.1.3 的隔离 launcher，未运行 Gradle、GPU、SDK 或帧率测试。

覆盖 FIFO、错误线程、槽位复用、旧句柄失效、容量统计、同线程阻塞拒绝、
纳秒/零超时、中断、生产/消费唤醒、关闭排空、native 错误、释放错误、
取消时仍在途的回调、retain 回调重入拒绝、能力检查失败和上传/间接参数快照。
测试用阻塞 fake backend/retention 验证 monitor 不跨回调持有。

本机证据位于忽略目录 `build/rgi-executor-check/compile.log` 和 `run.log`。
原生双线程资源场景及完整应用线程/窗口集成由主任务单独验收。
CPU 测试通过不代表新旧帧率门槛或完整像素一致性已经通过。
