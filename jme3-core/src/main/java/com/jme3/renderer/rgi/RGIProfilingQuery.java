/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors may
 *   be used to endorse or promote products derived from this software without
 *   specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.rgi;

/**
 * A backend-prepared measurement version for ordered GPU profiling commands.
 * The token identifies one measurement, not a mutable native query ID. Its
 * begin and end commands retain the same token; only the device thread creates,
 * polls and destroys native queries. CPU command completion and GPU fence
 * completion do not by themselves publish an available timing result.
 *
 * <p>This is a low-level adapter contract. Applications continue to use the
 * Renderer profiling API. A recording adapter translates its bounded task IDs
 * into independent measurement versions and publishes results without polling
 * the driver from the producer. Unsupported adapters must reject recording;
 * they must not return a fabricated zero duration. Context loss invalidates old
 * measurements. Close tasks during application cleanup, before device teardown.</p>
 *
 * <pre>{@code
 * // 第一步：初始化时检查能力并创建计时任务。
 * if (!renderer.getCaps().contains(Caps.GpuTimerQuery)) {
 *     throw new UnsupportedOperationException("GPU timing is unavailable");
 * }
 * int[] tasks = renderer.generateProfilingTasks(1);
 * // 第二步：在所属应用线程围住待测绘制，不能嵌套 elapsed-time query。
 * renderer.startProfiling(tasks[0]);
 * renderManager.renderGeometry(geometry);
 * renderer.stopProfiling();
 * // 第三步：后续帧非阻塞查询；该次测量完成前不要重用任务。
 * if (renderer.isTaskResultAvailable(tasks[0])) {
 *     long gpuNanoseconds = renderer.getProfilingTime(tasks[0]);
 * }
 * // 第四步：退出诊断时释放任务；设备负责在途 native query 的最终回收。
 * renderer.deleteProfilingTasks(tasks);
 * }</pre>
 */
public interface RGIProfilingQuery extends RGIResource {
}
