# 公开资源从 CPU 录制到 GPU 完成的所有权交接

这是阶段 1/2 的公开显式资源子集，以及后续阶段 3 的底层基础。
它不表示普通 Material 全链已经能双线程运行，也不表示 Vulkan 后端或 GPU 帧槽调度已经完成。
接口适用于设备公开创建的资源；legacy 导入对象不能借此冒充拥有稳定的 GPU 版本。

## 为什么 CPU 回放结束还不够

命令列表的 `EXECUTED` 只说明设备线程发出了命令，GPU 可能仍在读取缓冲和纹理。
如果立即覆盖缓冲、复用上传区或销毁依赖，只保留 Java 对象无法保证正确。

本实现使用两个独立的引用阶段：

1. 录制时，列表 scope 持有 CPU 引用，包含 binding、pipeline、vertex input 的传递依赖。
2. 回放前，在 CPU 引用仍存在时，预留 GPU 引用和一个完成点容量。
3. 逐条回放；结束后插入本批完成点，再释放 CPU 引用。
4. 完成点成功且由设备线程完成 native retire 后，归还 GPU 引用。
5. 请求销毁的资源须同时满足 CPU 引用为零、GPU 引用为零，才进入 native 清理队列。

GPU 使用记录持有独立的去重依赖数组，不引用可复用的列表数组或 scope 计数表。
因此可以在 GPU 尚未完成时复用 CPU 命令存储，但不能因此覆盖 GPU 所用的资源版本。

## API 与使用步骤

`RGIGpuResourceRetention` 是 `RGIRecordedResourceRetention` 的可选扩展。
普通调用者应使用 `RGICommandList.tryExecuteTrackedResources(device)`，无需手工管理 scope。
默认 `execute` / `executeResources` 路径不创建 GPU 使用记录或完成点；不会静默切换线程。

```java
// 第一步：在设备线程取得 provider；创建资源也必须在设备所属线程完成。
RGIResourceRetention retention = device.RGIGetResourceRetention();
RGICommandList commands = new RGICommandList(retention);

// 第二步：producer 录制有边界的批次，结束所有在列表内开启的 resource pass。
commands.begin();
commands.RGISetGraphicsPipeline(pipeline);
commands.RGISetShaderBindings(bindings);
commands.RGISetVertexInput(input);
commands.RGIDrawIndexedPrimitive(0, 3, 0, 1, 0, 3);
commands.seal();
// 通过已有线程安全队列发布 commands；列表自身不会创建线程。

// 第三步：设备线程在 pass 外预留 GPU 预算并回放。
RGIGpuCompletion completion = commands.tryExecuteTrackedResources(device);
if (completion == null) {
    // 临时预算不足；没有执行批内命令，commands 仍为 SEALED，CPU holds 不变。
    // 先按宿主预算推进较早的 GPU 完成点，稍后再尝试此批，不能覆盖它。
} else {
    // CPU 批次完成，可以通知 producer 回收该列表；GPU 引用独立存在。
    // completion 由宿主持有，并安全发布只读状态；native 操作仍属于设备线程。
}

// 第四步：设备线程用有限预算推进完成状态。每次循环最多一次 1ms 等待。
if (completion != null) {
    RGIGpuCompletion.Status status = device.RGIPollGpuCompletion(completion);
    if (status == RGIGpuCompletion.Status.PENDING) {
        status = device.RGIWaitGpuCompletion(completion, 1_000_000L);
    }
    if (status == RGIGpuCompletion.Status.SUCCEEDED) {
        device.RGIRetireGpuCompletion(completion);
        // 此时相应 GPU 引用已经归还。是否可更新还取决于其他 CPU/GPU 引用。
    } else if (status == RGIGpuCompletion.Status.FAILED) {
        // 记录 completion.getFailure()，停止复用该代资源，进入设备失效处理。
    }
}
```

示例省略创建资源的低层细节；应用层仍优先使用材质拥有的 `.j3md` 声明。
这个 API 不自动把普通 Material 转成公开显式资源命令。
可运行的原生覆盖继续使用 `jme3test.renderer.TestRGIResources`，由其类 Javadoc 给出命令和能力要求。

## 预算与缓冲版本

OpenGL 接入默认预算为 256 个 GPU 使用记录和 65,536 个依赖引用总和。
辅助实现可配置正数上限。一次使用内同一依赖只算一次；不同提交各自计数。
空命令批次仍占一个使用记录和一个完成点槽。
成功但尚未退休的提交也占预算；隔离中的失败提交同样占预算。

完成点槽在发出第一条命令之前预留，因此不会在整批绘制结束后才发现 completion 容量用尽。
临时达到任一预算时返回 null，不消费列表。单批依赖数超过整个引用预算则明确报错，不能无限重试。
记录采用每批一个使用对象、一个依赖数组、一个预留对象和一个完成 token，不能宣称零分配。

原地更新缓冲需要没有其他 CPU scope 和旧 GPU 提交使用该版本。
同一 scope 可以按录制顺序上传自己的独占版本，其本次 GPU 预留不阻止自己的上传。
旧提交仍引用该版本时，后续上传明确拒绝；推荐多个 GPU 缓冲版本/帧槽轮转，或先成功退休旧提交。
这里只提供资源引用预算，尚未把 `RGICommandExecutor` 的 CPU 槽改成 GPU 帧槽。

切回原 `executeResources` 前，先完成并退休此前受保护的提交。
CPU-only 回放本身不插入完成点，但不能绕过已有 GPU 引用对原地更新的保护。
未提供该扩展的 backend 会明确拒绝 tracked 入口，列表保持 SEALED；没有自动退化成不安全的回放。

## 失败、关闭和上下文丢失

开始回放后的任何异常都按“可能已经发出部分 GPU 命令”处理：
列表变为 FAILED，不允许重试该批；CPU holds 释放，GPU 依赖和预留容量进入隔离。
完成点提交失败、native WAIT_FAILED 也不能用来证明 GPU 已停止访问资源。
FAILED token 可以退休其 sync，但这不会归还隔离的 GPU 资源引用。

正常关闭先检查 CPU holds、GPU 使用和完成点均可安全结束，再执行资源清理。
尚在 PENDING 的提交不允许正常关闭。已成功的 token 可以由关闭流程退休后归还引用。
native sync 删除失败仍保持引用，后续可以重试；不会提前归还资源预算。

上下文失效时，设备首先冻结旧代资源 provider，再 abandon tracker。
这条路径不调用旧 native 名称的删除，不把旧 GPU 缓冲迁移到新 context。
准备线程仍可 discard 旧列表释放 CPU holds；在这些 CPU holds 全部结束前，invalidate 明确拒绝。
旧代冻结期间新 retain、上传、回放、native retirement drain 均不可继续。
之后设备清除旧 provider，重建新代资源和 tracker。

native fence/submit/retire 不在资源 registry monitor 内调用；producer 可以同时录制其他批次。
设备生命周期回调的重入会被拒绝，避免在交接途中关闭或修改资源所有权。
版本独占上传仍沿用原有 registry 锁覆盖“检查到写入”的原子区间。

## 当前验收范围

CPU 测试覆盖预算、不消费重试、传递引用、CPU 列表复用、GPU 完成前的更新/销毁拒绝、
失败隔离、提交异常、native 删除重试、跨线程录制、错误线程、回调重入和 context loss。
本轮 119 项隔离 CPU 测试全部通过：完成点 29、GPU 资源移交 27、原资源引用 6、
录制上传 9，以及现有命令列表/资源命令/屏障/执行器 48 项回归。
编译使用 JDK 25、Java 11 目标，测试使用 JUnit 6.1.3。
日志位于 `build/rgi-gpu-handoff-check/compile.log` 和 `run.log`，
统一原生测试由主任务执行并记录最终结果。
本实现没有运行 SDK，没有修改 shader 或光照功能，也没有据此声称通过实际场景 FPS/画质验收。
