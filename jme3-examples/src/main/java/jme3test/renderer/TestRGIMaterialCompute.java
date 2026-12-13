/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Box;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shader.bufferobject.BufferRegion;
import com.jme3.util.struct.StructStd140BufferObject;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import jme3test.material.TestUBO;

/**
 * Existing material-owned compute and structured UBO parity diagnostic. Requires
 * desktop OpenGL4.3, Vulkan and the optional Vulkan module on runtimeClasspath.
 * No controls; verifies GPU read/modify/write, partial CPU updates preserving GPU
 * data, complete overwrite, resize, deletion/reimport and structured UBO images.
 * Also checks GPU-written vertex aliases and vertex/fragment storage writes
 * followed by compute and CPU readback. The latter uses low-level inline shaders
 * to exercise backend stages; ordinary applications use material-owned declarations.
 * A 32-dispatch storage chain checks desktop SSBO publication against a CPU oracle
 * for 16384 values, without intermediate CPU waits or explicit barriers.
 * Queued shrinking/growing buffer limits verify logical SSBO range
 * lengths and data versions while the backend retains physical capacity.
 * Six queued partial CPU updates also cover aligned/unaligned ranges and large
 * transfers while preserving GPU-written bytes outside each range (128 KiB oracle).
 * GPU timestamp checks cover result polling, reuse and deletion before submission.
 * Pre-pass buffer preparation also checks indirect imports, count buffers and
 * CPU edits made after preparation. OpenGL may ignore the preparation hint.
 * Scoped indirect draws exercise prepared binding reuse with changing command
 * and count data. The example enables preparedDraws before creating the device;
 * applications may disable both preparedDraws and retainedGeometry before device
 * creation to restore ordinary binding. Source scopes are owner-thread only.
 * Uses unchanged VersionCompute.j3md and TestUBO.j3md assets. Not an FPS benchmark.
 *
 * <pre>{@code
 * // 第一步：在引擎 examples runtimeClasspath 运行，不启动 SDK。
 * java -cp <runtime-classpath> jme3test.renderer.TestRGIMaterialCompute --verify
 * // 第二步：用普通材质声明与设置 SSBO；设备必须支持 Caps.ComputeShader。
 * Material compute = new Material(assetManager, "Materials/FrameGraph/VersionCompute.j3md");
 * compute.setShaderStorageBufferObject("Values", buffer);
 * compute.setBoolean("Increment", true);
 * // 第三步：在 renderer 所属线程提交，并声明后续消费者。
 * compute.dispatchCompute(renderManager, 1, 1, 1);
 * renderer.resourceBarrier(RGIBarrier.STORAGE_BUFFER);
 * // CPU 命令批次可在 Pass 的第一笔绘制前准备，避免显式后端中途上传。
 * // 对所有批次调用此提示后再绘制；它不替代上面的 GPU 写入屏障。
 * renderer.prepareBufferObject(buffer);
 * // 可选：在创建设备前开启只读 UBO/SSBO 绘制记录；写入型缓冲继续走普通路径。
 * System.setProperty("jme.vulkan.preparedReadOnlyBuffers", "true");
 * // 用本例检查缓冲内容更新后的逐像素输出；下次启动设 false 恢复普通准备。
 * java -Djme.vulkan.preparedReadOnlyBuffers=true -Djme.vulkan.preparedDrawDiagnostics=true -cp <runtime-classpath> jme3test.renderer.TestRGIMaterialCompute
 * // 间接绘制仍使用 Renderer；稳定对象标识使后端按当前目标复用绘制记录。
 * try (Renderer.GeometryScope scope = renderer.beginGeometrySource(geometry)) {
 *     renderer.renderMeshIndirect(geometry.getMesh(), 0, commands, 0);
 * }
 * // 第四步：CPU 部分更新应标记对应 region，再 setUpdateNeeded(false)。
 * // 未修改的 GPU 数据继续保留；readBufferData 等待完成且不移动目标 position。
 * renderer.readBufferData(buffer, 0, bytes);
 * // 计时：仅在 Caps.GpuTimerQuery 可用时启用，轮询不阻塞或替代资源屏障。
 * int[] task = renderer.generateProfilingTasks(1);
 * renderer.startProfiling(task[0]);
 * compute.dispatchCompute(renderManager, 1, 1, 1);
 * renderer.stopProfiling();
 * // 后续帧中等 isTaskResultAvailable(task[0]) 为 true 后读取纳秒。
 * if (renderer.isTaskResultAvailable(task[0])) {
 *     long nanoseconds = renderer.getProfilingTime(task[0]);
 *     renderer.deleteProfilingTasks(task);
 * }
 * // 第五步：GPU 完成后清理 renderer；共享 CPU 对象不携带跨设备 GPU 历史。
 * }</pre>
 * Output root: -Drgi.materialCompute.output=PATH (default build/rgi-material-compute).
 */
public final class TestRGIMaterialCompute extends SimpleApplication {
    private static final int WIDTH = 80;
    private static final int HEIGHT = 64;

    public static void main(String[] args) {
        TestRGIMaterialCompute app = new TestRGIMaterialCompute();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setResolution(WIDTH, HEIGHT);
        settings.setVSync(false);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        RGIInterface device = null;
        try {
            getSceneServices().setEnabled(false);
            System.setProperty("jme.vulkan.preparedDraws", "true");
            device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv").getConstructor().newInstance();
            Renderer backend = (Renderer) device.getClass().getMethod("RGICreateRenderer").invoke(device);
            Path output = Path.of(System.getProperty("rgi.materialCompute.output", "build/rgi-material-compute"));
            Files.createDirectories(output);
            verifyCompute(renderer, "opengl", output);
            verifyCompute(backend, "vulkan", output);
            verifyDispatchChain(renderer, "opengl", output);
            verifyDispatchChain(backend, "vulkan", output);
            verifyQueuedBufferUpdates(renderer, "opengl", output);
            verifyQueuedBufferUpdates(backend, "vulkan", output);
            verifyStreamingLimits(renderer, "opengl", output);
            verifyStreamingLimits(backend, "vulkan", output);
            verifyTimers(renderer, "opengl");
            verifyTimers(backend, "vulkan");
            verifyGraphicsStorage(renderer, "opengl", output);
            verifyGraphicsStorage(backend, "vulkan", output);
            equal(verifyUniforms(renderer, "opengl", output), verifyUniforms(backend, "vulkan", output), "UBO");
            byte[][] referenceAlias = verifyVertexAlias(renderer, "opengl", output);
            byte[][] actualAlias = verifyVertexAlias(backend, "vulkan", output);
            equal(referenceAlias, actualAlias, "vertex alias");
            System.out.println("RGI_MATERIAL_COMPUTE_OK computeChecks=16 graphicsStorageChecks=4 uboImages=4 aliasImages="
                    + actualAlias.length + " exact=true");
            stop();
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        } finally {
            if (device != null) {
                device.RGICloseResourceCommands();
            }
        }
    }

    private static void equal(byte[][] reference, byte[][] actual, String label) {
        for (int frame = 0; frame < reference.length; frame++) {
            if (!Arrays.equals(reference[frame], actual[frame])) {
                throw new AssertionError(label + " image differs at frame " + frame);
            }
        }
    }

    private void verifyDispatchChain(Renderer backend, String name, Path output) throws Exception {
        int elements = 16384;
        int dispatches = 32;
        BufferObject storage = new BufferObject();
        storage.initializeEmpty(elements * 4);
        storage.setBinding(0);
        ByteBuffer initial = storage.getData();
        for (int i = 0; i < elements; i++) {
            initial.putInt(i * 4, i);
        }
        storage.setUpdateNeeded();
        com.jme3.shader.Shader shader = new com.jme3.shader.Shader();
        shader.addSource(com.jme3.shader.Shader.ShaderType.Compute, "StorageDispatchChain.comp",
                "layout(local_size_x=64) in; layout(std430,binding=0) buffer m_Values { uint values[]; };\n"
                + "void main() { uint i=gl_GlobalInvocationID.x; values[i]=values[i]*1664525u+1013904223u; }", "", "GLSL430");
        shader.getBufferBlock("m_Values").setBufferObject(com.jme3.shader.ShaderBufferBlock.BufferType.ShaderStorageBufferObject, storage);
        for (int i = 0; i < dispatches; i++) {
            backend.prepareShader(shader);
            backend.dispatchCompute(elements / 64, 1, 1);
        }
        // No explicit barrier/CPU read between dispatches: desktop legacy SSBO publication is required.
        ByteBuffer result = BufferUtils.createByteBuffer(elements * 4);
        backend.readBufferData(storage, 0, result);
        for (int i = 0; i < elements; i++) {
            int expected = i;
            for (int step = 0; step < dispatches; step++) {
                expected = expected * 1664525 + 1013904223;
            }
            if (result.getInt(i * 4) != expected) {
                throw new AssertionError("Dependent dispatch read stale storage: " + name + " index=" + i);
            }
        }
        byte[] bytes = new byte[result.capacity()];
        result.clear();
        result.get(bytes);
        Files.write(output.resolve(name + "-dispatch-chain.bin"), bytes);
        backend.deleteShader(shader);
        backend.deleteBuffer(storage);
        backend.postFrame();
        System.out.println("RGI_DISPATCH_CHAIN_OK backend=" + name + " dispatches=" + dispatches + " values=" + elements);
    }

    private void verifyQueuedBufferUpdates(Renderer backend, String name, Path output) throws Exception {
        int elements = 32768;
        BufferObject storage = new BufferObject();
        storage.initializeEmpty(elements * 4);
        storage.setBinding(0);
        ByteBuffer expected = BufferUtils.createByteBuffer(elements * 4);
        com.jme3.shader.Shader shader = new com.jme3.shader.Shader();
        shader.addSource(com.jme3.shader.Shader.ShaderType.Compute, "QueuedBufferUpdates.comp",
                "layout(local_size_x=64) in; layout(std430,binding=0) buffer m_Values { uint values[]; };\n"
                + "void main() { values[gl_GlobalInvocationID.x] += 1u; }", "", "GLSL430");
        shader.getBufferBlock("m_Values").setBufferObject(com.jme3.shader.ShaderBufferBlock.BufferType.ShaderStorageBufferObject, storage);
        backend.prepareShader(shader);
        backend.dispatchCompute(elements / 64, 1, 1);
        for (int i = 0; i < elements; i++) {
            expected.putInt(i * 4, 1);
        }
        int[] offsets = {4, 1, 16, 5, 8, 7};
        int[] sizes = {4, 1, 4096, 4097, 65540, 3};
        for (int update = 0; update < sizes.length; update++) {
            int offset = offsets[update];
            int size = sizes[update];
            storage.setRegions(Arrays.asList(new BufferRegion(0, offset - 1),
                    new BufferRegion(offset, offset + size - 1), new BufferRegion(offset + size, elements * 4 - 1)));
            storage.getRegion(0).clearDirty();
            storage.getRegion(2).clearDirty();
            for (int i = 0; i < size; i++) {
                byte value = (byte) (update * 17 + i);
                storage.getData().put(offset + i, value);
                expected.put(offset + i, value);
            }
            storage.setUpdateNeeded(false);
            backend.prepareShader(shader);
            backend.dispatchCompute(elements / 64, 1, 1);
            for (int i = 0; i < elements; i++) {
                expected.putInt(i * 4, expected.getInt(i * 4) + 1);
            }
        }
        ByteBuffer result = BufferUtils.createByteBuffer(elements * 4);
        backend.readBufferData(storage, 0, result);
        for (int i = 0; i < result.capacity(); i++) {
            if (result.get(i) != expected.get(i)) {
                throw new AssertionError(name + " queued partial buffer update corrupted byte " + i);
            }
        }
        byte[] bytes = new byte[result.capacity()];
        result.get(bytes);
        Files.write(output.resolve(name + "-queued-buffer-updates.bin"), bytes);
        backend.deleteShader(shader);
        backend.deleteBuffer(storage);
        backend.postFrame();
        System.out.println("RGI_QUEUED_BUFFER_UPDATES_OK backend=" + name
                + " updates=6 alignedAndUnaligned=true bytes=" + bytes.length);
    }

    private void verifyStreamingLimits(Renderer backend, String name, Path output) throws Exception {
        int[] sizes = {256, 64, 192, 768, 32, 512};
        BufferObject storage = new BufferObject();
        storage.initializeEmpty(1024);
        storage.setBinding(0);
        BufferObject results = new BufferObject();
        results.initializeEmpty(sizes.length * 8);
        results.setBinding(1);
        com.jme3.shader.Shader shader = new com.jme3.shader.Shader();
        shader.addSource(com.jme3.shader.Shader.ShaderType.Compute, "StreamingLimits.comp",
                "layout(local_size_x=1) in; layout(std430,binding=0) readonly buffer m_Values { uint values[]; };\n"
                + "layout(std430,binding=1) buffer m_Results { uvec2 results[]; }; uniform int m_Step;\n"
                + "void main() { uint n=uint(values.length()); results[m_Step]=uvec2(n,values[n-1u]); }", "", "GLSL430");
        shader.getBufferBlock("m_Values").setBufferObject(com.jme3.shader.ShaderBufferBlock.BufferType.ShaderStorageBufferObject, storage);
        shader.getBufferBlock("m_Results").setBufferObject(com.jme3.shader.ShaderBufferBlock.BufferType.ShaderStorageBufferObject, results);
        for (int step = 0; step < sizes.length; step++) {
            ByteBuffer data = storage.getData();
            data.clear().limit(sizes[step]);
            data.putInt(sizes[step] - 4, step * 31 + 7);
            storage.setUpdateNeeded();
            shader.getUniform("m_Step").setValue(com.jme3.shader.VarType.Int, step);
            backend.prepareShader(shader);
            backend.dispatchCompute(1, 1, 1);
        }
        ByteBuffer captured = BufferUtils.createByteBuffer(sizes.length * 8);
        backend.readBufferData(results, 0, captured);
        for (int step = 0; step < sizes.length; step++) {
            if (captured.getInt(step * 8) != sizes[step] / 4
                    || captured.getInt(step * 8 + 4) != step * 31 + 7) {
                throw new AssertionError(name + " streaming buffer range/version mismatch at " + step);
            }
        }
        byte[] bytes = new byte[captured.remaining()];
        captured.get(bytes);
        Files.write(output.resolve(name + "-streaming-limits.bin"), bytes);
        backend.deleteShader(shader);
        backend.deleteBuffer(storage);
        backend.deleteBuffer(results);
        backend.postFrame();
        System.out.println("RGI_STREAMING_LIMITS_OK backend=" + name + " queuedChanges=" + sizes.length);
    }

    private void verifyTimers(Renderer backend, String name) {
        if (!backend.getCaps().contains(com.jme3.renderer.Caps.GpuTimerQuery)) {
            throw new AssertionError("GPU timer capability unavailable: " + name);
        }
        RenderManager manager = new RenderManager(backend);
        BufferObject storage = new BufferObject();
        storage.initializeEmpty(4);
        storage.setBinding(0);
        storage.setUpdateNeeded();
        Material compute = new Material(assetManager, "Materials/FrameGraph/VersionCompute.j3md");
        compute.setShaderStorageBufferObject("Values", storage);
        compute.setBoolean("Increment", true);
        int[] tasks = backend.generateProfilingTasks(2);
        long total = 0;
        for (int frame = 0; frame < 4; frame++) {
            backend.startProfiling(tasks[0]);
            if (!backend.isProfilingActive()) {
                throw new AssertionError("GPU profiling did not start");
            }
            for (int dispatch = 0; dispatch < 32; dispatch++) {
                compute.dispatchCompute(manager, 1, 1, 1);
            }
            backend.stopProfiling();
            if (backend.isProfilingActive() || name.equals("vulkan") && backend.isTaskResultAvailable(tasks[0])) {
                throw new AssertionError("Query reported the wrong state or an old unsubmitted generation");
            }
            backend.postFrame();
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (!backend.isTaskResultAvailable(tasks[0])) {
                if (System.nanoTime() > deadline) {
                    throw new AssertionError("GPU timer completion timed out: " + name);
                }
                Thread.yield();
            }
            long elapsed = backend.getProfilingTime(tasks[0]);
            if (elapsed <= 0 || elapsed > 5_000_000_000L || backend.isGpuTimingDisjoint()) {
                throw new AssertionError("Invalid GPU elapsed time: " + elapsed);
            }
            total += elapsed;
        }
        backend.startProfiling(tasks[1]);
        compute.dispatchCompute(manager, 1, 1, 1);
        backend.stopProfiling();
        backend.deleteProfilingTasks(tasks);
        backend.deleteBuffer(storage);
        backend.postFrame();
        System.out.println("RGI_GPU_TIMING_OK backend=" + name + " reusedIntervals=4 pendingDeletion=true totalNs=" + total);
    }

    private void verifyGraphicsStorage(Renderer backend, String name, Path output) throws Exception {
        RenderManager manager = new RenderManager(backend);
        BufferObject storage = new BufferObject();
        storage.initializeEmpty((6 + WIDTH * HEIGHT) * 4);
        storage.setBinding(0);
        storage.setUpdateNeeded();
        com.jme3.shader.Shader shader = new com.jme3.shader.Shader();
        String block = "layout(std430,binding=0) buffer m_Values { uint values[]; }; uniform int m_Seed;\n";
        shader.addSource(com.jme3.shader.Shader.ShaderType.Vertex, "StorageWrites.vert", block
                + "in vec3 inPosition; void main() { values[gl_VertexID]=uint(m_Seed+gl_VertexID); gl_Position=vec4(inPosition,1); }", "", "GLSL430");
        shader.addSource(com.jme3.shader.Shader.ShaderType.Fragment, "StorageWrites.frag", block
                + "out vec4 result; void main() { uint index=uint(gl_FragCoord.y)*" + WIDTH + "u+uint(gl_FragCoord.x);\n"
                + "values[6u+index]=uint(m_Seed)+index; result=vec4(0,1,0,1); }", "", "GLSL430");
        shader.getBufferBlock("m_Values").setBufferObject(com.jme3.shader.ShaderBufferBlock.BufferType.ShaderStorageBufferObject, storage);
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{-1,-1,0, 1,-1,0, 1,1,0, -1,-1,0, 1,1,0, -1,1,0});
        FrameBuffer target = new FrameBuffer(WIDTH, HEIGHT, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        Material compute = new Material(assetManager, "Materials/FrameGraph/VersionCompute.j3md");
        compute.setShaderStorageBufferObject("Values", storage);
        compute.setBoolean("Increment", true);
        for (int frame = 0; frame < 4; frame++) {
            int seed = frame * 13 + 19;
            backend.setFrameBuffer(target);
            backend.setViewPort(0, 0, WIDTH, HEIGHT);
            backend.prepareRenderState(com.jme3.material.RenderState.NULL);
            shader.getUniform("m_Seed").setValue(com.jme3.shader.VarType.Int, seed);
            backend.prepareShader(shader);
            backend.renderMesh(mesh, 0, 1, null);
            backend.resourceBarrier(RGIBarrier.STORAGE_BUFFER);
            compute.dispatchCompute(manager, 1, 1, 1);
            backend.resourceBarrier(RGIBarrier.BUFFER_TRANSFER);
            ByteBuffer bytes = BufferUtils.createByteBuffer(storage.getDataSize());
            backend.readBufferData(storage, 0, bytes);
            for (int i = 0; i < bytes.capacity() / 4; i++) {
                int expected = seed + (i < 6 ? i : i - 6) + (i == 0 ? 1 : 0);
                if (bytes.getInt(i * 4) != expected) {
                    throw new AssertionError("Graphics storage mismatch: " + name + " frame=" + frame + " index=" + i);
                }
            }
            byte[] data = new byte[bytes.remaining()];
            bytes.get(data);
            Files.write(output.resolve(name + "-graphics-storage-" + frame + ".bin"), data);
            if (frame == 1) {
                backend.deleteShader(shader);
                backend.postFrame();
            }
        }
        backend.setFrameBuffer(null);
        backend.deleteFrameBuffer(target);
        backend.deleteShader(shader);
        backend.deleteBuffer(storage);
        backend.postFrame();
    }

    private byte[][] verifyVertexAlias(Renderer backend, String name, Path output) throws Exception {
        RenderManager manager = new RenderManager(backend);
        Camera camera = new Camera(WIDTH, HEIGHT);
        camera.setParallelProjection(true);
        camera.setFrustum(.1f, 10, -1, 1, 1, -1);
        camera.setLocation(new Vector3f(0, 0, 2));
        camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        FrameBuffer target = new FrameBuffer(WIDTH, HEIGHT, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        Material surface = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        surface.setColor("Color", ColorRGBA.Green);
        float[] vertices = {-.8f, -.6f, 0, .8f, -.6f, 0, 0, .8f, 0};
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3, vertices);
        mesh.setBuffer(VertexBuffer.Type.Index, 3, new int[]{0, 1, 2});
        Geometry geometry = new Geometry("GPU vertex view", mesh);
        geometry.setMaterial(surface);
        geometry.updateGeometricState();
        BufferObject storage = new BufferObject();
        storage.initializeEmpty(vertices.length * 4);
        storage.getData().asFloatBuffer().put(vertices);
        storage.setUpdateNeeded();
        backend.updateShaderStorageBufferObjectData(storage);
        backend.shareVertexBufferStorage(mesh.getBuffer(VertexBuffer.Type.Position), storage);
        Material compute = new Material(assetManager, "Materials/FrameGraph/VersionCompute.j3md");
        compute.setShaderStorageBufferObject("Values", storage);
        compute.setBoolean("Increment", false);
        compute.dispatchCompute(manager, 1, 1, 1);
        backend.resourceBarrier(RGIBarrier.VERTEX_BUFFER);
        float[] expectedVertices = vertices.clone();
        expectedVertices[0] = Float.intBitsToFloat(41);
        Mesh expectedMesh = new Mesh();
        expectedMesh.setBuffer(VertexBuffer.Type.Position, 3, expectedVertices);
        expectedMesh.setBuffer(VertexBuffer.Type.Index, 3, new int[]{0, 1, 2});
        Geometry expected = new Geometry("Reference", expectedMesh);
        expected.setMaterial(surface);
        expected.updateGeometricState();
        backend.setFrameBuffer(target);
        manager.setCamera(camera, false);
        backend.setBackgroundColor(ColorRGBA.Black);
        backend.clearBuffers(true, false, false);
        manager.renderGeometry(expected);
        byte[] reference = pixels(backend, target);
        backend.clearBuffers(true, false, false);
        byte[] empty = pixels(backend, target);
        if (Arrays.equals(reference, empty)) {
            throw new AssertionError("Vertex alias reference is empty");
        }
        byte[][] images = new byte[8][];
        manager.renderGeometry(geometry);
        images[0] = pixels(backend, target);
        if (!Arrays.equals(reference, images[0])) {
            throw new AssertionError(name + " uploaded stale CPU vertex contents over GPU storage");
        }
        // The ordinary material has prepared the graphics shader/state. Draw the same
        // imported mesh through indirect adapters without changing the material.
        BufferObject commands = new BufferObject();
        commands.initializeEmpty(60);
        commands.getData().asIntBuffer().put(new int[]{0, 0, 0, 0, 0, 3, 1, 0, 0, 0, 3, 1, 0, 0, 0});
        commands.setUpdateNeeded();
        backend.clearBuffers(true, false, false);
        backend.prepareBufferObject(commands);
        backend.prepareBufferObject(storage);
        try (Renderer.GeometryScope scope = backend.beginGeometrySource(geometry)) {
            backend.renderMeshIndirect(mesh, 0, commands, 20);
        }
        images[1] = pixels(backend, target);
        backend.clearBuffers(true, false, false);
        try (Renderer.GeometryScope scope = backend.beginGeometrySource(geometry)) {
            backend.renderMeshMultiDrawIndirect(mesh, commands, 20, 2, null);
        }
        images[2] = pixels(backend, target);
        for (int frame = 1; frame < 3; frame++) {
            if (!Arrays.equals(reference, images[frame])) {
                throw new AssertionError(name + " ordinary indirect adapter differs at " + frame);
            }
        }
        BufferObject counter = new BufferObject();
        counter.initializeEmpty(4);
        BufferObject packed = new BufferObject();
        packed.initializeEmpty(40);
        packed.getData().asIntBuffer().put(new int[]{3, 1, 0, 0, 0, 3, 1, 0, 0, 0});
        packed.setUpdateNeeded();
        for (int drawCount = 0; drawCount < 3; drawCount++) {
            counter.getData().putInt(0, drawCount);
            counter.setUpdateNeeded();
            backend.clearBuffers(true, false, false);
            backend.prepareBufferObject(packed);
            backend.prepareBufferObject(counter);
            try (Renderer.GeometryScope scope = backend.beginGeometrySource(geometry)) {
                backend.renderMeshCompactedIndirect(mesh, packed, counter, packed, 2, null, new int[]{3, 3});
            }
            images[3 + drawCount] = pixels(backend, target);
            if (!Arrays.equals(drawCount == 0 ? empty : reference, images[3 + drawCount])) {
                throw new AssertionError(name + " ordinary counted indirect adapter differs at " + drawCount);
            }
        }
        for (int phase = 0; phase < 2; phase++) {
            backend.clearBuffers(true, false, false);
            backend.prepareBufferObject(commands);
            // Preparation is a hint, not a freeze: later CPU edits still win.
            commands.getData().putInt(20, phase == 0 ? 0 : 3);
            commands.setUpdateNeeded();
            try (Renderer.GeometryScope scope = backend.beginGeometrySource(geometry)) {
                backend.renderMeshIndirect(mesh, 0, commands, 20);
            }
            images[6 + phase] = pixels(backend, target);
            if (!Arrays.equals(phase == 0 ? empty : reference, images[6 + phase])) {
                throw new AssertionError(name + " ignored an edit after buffer preparation: " + phase);
            }
        }
        for (int frame = 0; frame < images.length; frame++) {
            Files.write(output.resolve(name + "-alias-" + frame + ".rgba"), images[frame]);
        }
        backend.deleteBuffer(commands);
        backend.deleteBuffer(packed);
        backend.deleteBuffer(counter);
        backend.deleteBuffer(storage);
        backend.postFrame();
        if (name.equals("opengl")) {
            backend.setFrameBuffer(null);
            backend.deleteFrameBuffer(target);
        }
        return images;
    }

    private static byte[] pixels(Renderer backend, FrameBuffer target) {
        ByteBuffer data = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
        backend.readFrameBufferWithFormat(target, data, Image.Format.RGBA8);
        byte[] result = new byte[data.remaining()];
        data.get(result);
        return result;
    }

    private void verifyCompute(Renderer backend, String name, Path output) throws Exception {
        RenderManager manager = new RenderManager(backend);
        BufferObject buffer = new BufferObject();
        buffer.initializeEmpty(64);
        buffer.setRegions(Arrays.asList(new BufferRegion(0, 3), new BufferRegion(4, 63)));
        Material compute = new Material(assetManager, "Materials/FrameGraph/VersionCompute.j3md");
        compute.setShaderStorageBufferObject("Values", buffer);
        compute.setBoolean("Increment", false);
        compute.dispatchCompute(manager, 1, 1, 1);
        backend.resourceBarrier(RGIBarrier.STORAGE_BUFFER);
        compute.setBoolean("Increment", true);
        for (int frame = 0; frame < 4; frame++) {
            ByteBuffer tail = buffer.getRegion(1).getData();
            for (int i = 0; i < tail.capacity() / 4; i++) {
                tail.putInt(i * 4, frame + 100 + i);
            }
            buffer.getRegion(1).markDirty();
            buffer.setUpdateNeeded(false);
            compute.dispatchCompute(manager, 1, 1, 1);
            backend.resourceBarrier(RGIBarrier.STORAGE_BUFFER);
            checkBuffer(backend, buffer, 42 + frame, frame + 100, 64, output.resolve(name + "-partial-" + frame + ".bin"));
            backend.postFrame();
        }
        buffer.getData().putInt(0, 90);
        buffer.setUpdateNeeded();
        compute.dispatchCompute(manager, 1, 1, 1);
        checkBuffer(backend, buffer, 91, 103, 64, output.resolve(name + "-overwrite.bin"));
        backend.deleteBuffer(buffer);
        compute.dispatchCompute(manager, 1, 1, 1);
        checkBuffer(backend, buffer, 91, 103, 64, output.resolve(name + "-reimport.bin"));
        buffer.unsetRegions();
        buffer.initializeEmpty(128);
        buffer.getData().putInt(0, 200);
        buffer.setUpdateNeeded();
        compute.dispatchCompute(manager, 1, 1, 1);
        checkBuffer(backend, buffer, 201, 0, 128, output.resolve(name + "-resize.bin"));
        compute.dispatchCompute(manager, 1, 1, 1);
        checkBuffer(backend, buffer, 202, 0, 128, output.resolve(name + "-reuse.bin"));
        backend.deleteBuffer(buffer);
        backend.postFrame();
    }

    private static void checkBuffer(Renderer backend, BufferObject buffer, int first, int tail,
            int bytes, Path file) throws Exception {
        backend.resourceBarrier(RGIBarrier.BUFFER_TRANSFER | RGIBarrier.STORAGE_BUFFER);
        ByteBuffer result = BufferUtils.createByteBuffer(bytes + 8);
        result.position(4).limit(bytes + 4);
        backend.readBufferData(buffer, 0, result);
        if (result.position() != 4 || result.limit() != bytes + 4) {
            throw new AssertionError("Buffer readback changed destination bounds");
        }
        byte[] raw = new byte[bytes];
        result.duplicate().get(raw);
        Files.write(file, raw);
        if (result.getInt(4) != first) {
            throw new AssertionError(file + " first=" + result.getInt(4) + " expected=" + first);
        }
        for (int i = 1; i < bytes / 4; i++) {
            int expected = tail == 0 ? 0 : tail + i - 1;
            if (result.getInt(4 + i * 4) != expected) {
                throw new AssertionError(file + " lost untouched value at " + i);
            }
        }
    }

    private byte[][] verifyUniforms(Renderer backend, String name, Path output) throws Exception {
        RenderManager manager = new RenderManager(backend);
        Camera camera = new Camera(WIDTH, HEIGHT);
        camera.setFrustumPerspective(50, (float) WIDTH / HEIGHT, .1f, 20);
        camera.setLocation(new Vector3f(0, 0, 4));
        camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        FrameBuffer target = new FrameBuffer(WIDTH, HEIGHT, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        TestUBO.Lights values = new TestUBO.Lights();
        StructStd140BufferObject first = new StructStd140BufferObject(values);
        StructStd140BufferObject second = first.clone();
        Material material = new Material(assetManager, "jme3test/ubo/TestUBO.j3md");
        material.setUniformBufferObject("TestStruct1", first);
        material.setUniformBufferObject("TestStruct2", second);
        Geometry geometry = new Geometry("UBO", new Box(1, 1, 1));
        geometry.setMaterial(material);
        geometry.updateGeometricState();
        byte[][] images = new byte[4][];
        for (int frame = 0; frame < images.length; frame++) {
            values.test8.setValue(frame % 2 == 0 ? 999999 : 1);
            values.test13.setValue(111);
            second.update(values);
            backend.setFrameBuffer(target);
            manager.setCamera(camera, false);
            backend.setBackgroundColor(ColorRGBA.Black);
            backend.clearBuffers(true, false, false);
            manager.renderGeometry(geometry);
            ByteBuffer pixels = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
            backend.readFrameBufferWithFormat(target, pixels, Image.Format.RGBA8);
            images[frame] = new byte[pixels.remaining()];
            pixels.get(images[frame]);
            Files.write(output.resolve(name + "-ubo-" + frame + ".rgba"), images[frame]);
            int center = (HEIGHT / 2 * WIDTH + WIDTH / 2) * 4;
            int channel = frame % 2 == 0 ? 1 : 0;
            if (Byte.toUnsignedInt(images[frame][center + channel]) != 255
                    || images[frame][center + 1 - channel] != 0) {
                throw new AssertionError(name + " incorrect UBO color at frame " + frame);
            }
            backend.postFrame();
        }
        if (name.equals("opengl")) {
            backend.setFrameBuffer(null);
            backend.deleteFrameBuffer(target);
        }
        return images;
    }
}
