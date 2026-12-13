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
import com.jme3.material.RenderState;
import com.jme3.material.RenderState.StencilOperation;
import com.jme3.material.RenderState.TestFunction;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.rgi.*;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.shader.VarType;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Offscreen fixed-function state diagnostic. Requires OpenGL 4.3 or Vulkan 1.0.
 * Entry: main; no input controls. Covers all blend presets, separate RGB/alpha
 * equations, all custom blend factors, both triangle windings, color masking,
 * explicit depth formats, all depth comparisons with/without depth writes and
 * front/back stencil operations on stencil-fail, depth-fail and pass routes.
 * Inline GLSL is a low-level fixture, not the application Material API.
 *
 * <pre>{@code
 * // 第一步：用相同 examples runtimeClasspath 运行两个后端，不启动 SDK。
 * java -cp <examples-runtime-classpath> jme3test.renderer.TestRGIRenderStates --verify
 * java -cp <examples-runtime-classpath> jme3test.renderer.TestRGIRenderStates --vulkan
 * // 第二步：设置 RenderState，再创建不可变 RGIGraphicsPipeline。
 * // 第三步：交替绑定不同颜色与管线，检查剔除、混合及颜色写入开关。
 * // 第四步：逐字节比较 build/rgi-render-states/{opengl,vulkan} 下的 RGBA。
 * }</pre>
 *
 * <p>All creation, submission and cleanup use the owning thread. Dependencies
 * stay alive until readback completes. No fallback or shader asset modification.
 * Output root: -Drgi.states.output=PATH. This verifies fixed state, not FPS parity.
 */
public final class TestRGIRenderStates extends SimpleApplication {
    private static final int WIDTH = 160;
    private static final int HEIGHT = 112;
    private static final String VERTEX = "layout(location=0) in vec2 inPosition; uniform float u_Depth;\n"
            + "void main() { gl_Position=vec4(inPosition,u_Depth,1); }";
    private static final String FRAGMENT = "uniform vec4 u_Color;\n"
            + "layout(location=0) out vec4 result; void main() { result=u_Color; }";

    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--vulkan")) {
            RGIInterface device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv")
                    .getConstructor().newInstance();
            try {
                verify(device, "vulkan");
            } finally {
                device.RGICloseResourceCommands();
            }
            return;
        }
        TestRGIRenderStates app = new TestRGIRenderStates();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setGraphicsDebug(true);
        settings.setAudioRenderer(null);
        settings.setResolution(WIDTH, HEIGHT);
        settings.setVSync(false);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        RGIInterface device = ((RGIRenderer) renderer).getRGI();
        try {
            getSceneServices().setEnabled(false);
            verify(device, "opengl");
            device.RGICloseResourceCommands();
            stop();
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        }
    }

    private static void verify(RGIInterface device, String backend) throws Exception {
        RGIShaderProgram program = device.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430", VERTEX, ""),
                new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430", FRAGMENT, "")));
        // 左侧逆时针、右侧顺时针；像素位置能区分剔除方向，不能只比较像素数量。
        float[] positions = {-.9f, -.75f, -.1f, -.75f, -.5f, .75f,
                .1f, -.75f, .5f, .75f, .9f, -.75f};
        ByteBuffer data = BufferUtils.createByteBuffer(positions.length * 4).order(ByteOrder.nativeOrder());
        for (float value : positions) {
            data.putFloat(value);
        }
        data.flip();
        RGIBuffer vertex = device.RGICreateBufferResource(
                new RGIBuffer.Descriptor(data.remaining(), RGIBuffer.Descriptor.Usage.VERTEX), data);
        RGIVertexLayout layout = new RGIVertexLayout(new RGIVertexLayout.Attribute(
                0, 0, VertexBuffer.Type.Position, VertexBuffer.Format.Float, 2, 8, 0, 0, false));
        RGIVertexInput input = device.RGICreateVertexInput(new RGIVertexInput.Descriptor(null, null, 0,
                new RGIVertexInput.Attribute(vertex, VertexBuffer.Type.Position, VertexBuffer.Format.Float, 2, 8, 0, 0, false)));
        RGIShaderBindings first = binding(device, program, new ColorRGBA(.7f, .2f, .4f, .6f));
        RGIShaderBindings second = binding(device, program, new ColorRGBA(.1f, .6f, .3f, .3f));
        RGIRenderTarget target = device.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(WIDTH, HEIGHT));
        RenderState state = new RenderState();
        state.setDepthTest(false);
        state.setDepthWrite(false);
        state.setFaceCullMode(RenderState.FaceCullMode.Off);
        Path root = Path.of(System.getProperty("rgi.states.output", "build/rgi-render-states"), backend);
        Files.createDirectories(root);
        for (RenderState.BlendMode mode : RenderState.BlendMode.values()) {
            state.setBlendMode(mode);
            render(device, program, layout, state, target, input, first, second, root, "blend-" + mode);
        }
        state.setBlendMode(RenderState.BlendMode.Custom);
        state.setCustomBlendFactors(RenderState.BlendFunc.Src_Alpha, RenderState.BlendFunc.One_Minus_Src_Alpha,
                RenderState.BlendFunc.One, RenderState.BlendFunc.One);
        for (RenderState.BlendEquation color : RenderState.BlendEquation.values()) {
            for (RenderState.BlendEquationAlpha alpha : RenderState.BlendEquationAlpha.values()) {
                state.setBlendEquation(color);
                state.setBlendEquationAlpha(alpha);
                render(device, program, layout, state, target, input, first, second, root, "equation-" + color + "-" + alpha);
            }
        }
        state.setBlendEquation(RenderState.BlendEquation.Add);
        state.setBlendEquationAlpha(RenderState.BlendEquationAlpha.InheritColor);
        for (RenderState.BlendFunc factor : RenderState.BlendFunc.values()) {
            state.setCustomBlendFactors(factor, RenderState.BlendFunc.One, factor, RenderState.BlendFunc.One);
            render(device, program, layout, state, target, input, first, second, root, "factor-" + factor);
        }
        state.setBlendMode(RenderState.BlendMode.Off);
        byte[] all = null;
        for (RenderState.FaceCullMode cull : RenderState.FaceCullMode.values()) {
            state.setFaceCullMode(cull);
            byte[] pixels = render(device, program, layout, state, target, input, first, second, root, "cull-" + cull);
            if (cull == RenderState.FaceCullMode.Off) {
                all = pixels;
            }
            int left = Byte.toUnsignedInt(pixels[((HEIGHT / 2) * WIDTH + WIDTH / 4) * 4 + 1]);
            int right = Byte.toUnsignedInt(pixels[((HEIGHT / 2) * WIDTH + 3 * WIDTH / 4) * 4 + 1]);
            boolean expectLeft = cull == RenderState.FaceCullMode.Off || cull == RenderState.FaceCullMode.Back;
            boolean expectRight = cull == RenderState.FaceCullMode.Off || cull == RenderState.FaceCullMode.Front;
            if ((left > 100) != expectLeft || (right > 100) != expectRight) {
                throw new AssertionError("Incorrect winding/cull coverage " + cull + ": " + left + "/" + right);
            }
        }
        state.setFaceCullMode(RenderState.FaceCullMode.Off);
        state.setColorWrite(false);
        render(device, program, layout, state, target, input, first, second, root, "write-disabled");
        state.setColorWrite(true);
        if (!Arrays.equals(all, render(device, program, layout, state, target, input, first, second, root, "restored"))) {
            throw new AssertionError("State restoration changed pixels");
        }
        verifyDepth(device, program, layout, input, root);
        verifyStencil(device, program, layout, input, root);
        System.out.println("RGI_RENDER_STATES_OK backend=" + backend);
    }

    private static RGIShaderBindings binding(RGIInterface device, RGIShaderProgram program, ColorRGBA color) {
        return binding(device, program, color, 0);
    }

    private static RGIShaderBindings binding(RGIInterface device, RGIShaderProgram program, ColorRGBA color, float depth) {
        return device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(program,
                new RGIShaderBindings.Value("u_Color", VarType.Vector4, color),
                new RGIShaderBindings.Value("u_Depth", VarType.Float, depth)));
    }

    private static void verifyDepth(RGIInterface device, RGIShaderProgram program, RGIVertexLayout layout,
            RGIVertexInput input, Path root) throws Exception {
        RGIShaderBindings seed = binding(device, program, ColorRGBA.Red, 0);
        RGIShaderBindings[] tests = {binding(device, program, ColorRGBA.Green, -.5f),
            binding(device, program, ColorRGBA.Green, 0), binding(device, program, ColorRGBA.Green, .5f)};
        RGIShaderBindings probe = binding(device, program, ColorRGBA.Blue, .25f);
        RenderState state = new RenderState();
        state.setFaceCullMode(RenderState.FaceCullMode.Off);
        for (Image.Format format : new Image.Format[]{Image.Format.Depth16, Image.Format.Depth24,
            Image.Format.Depth32F, Image.Format.Depth24Stencil8}) {
            RGIRenderTarget target = device.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(WIDTH, HEIGHT, format));
            state.setDepthTest(true);
            state.setDepthWrite(true);
            state.setDepthFunc(RenderState.TestFunction.Always);
            RGIGraphicsPipeline initial = depthPipeline(device, program, layout, state, format);
            state.setDepthFunc(RenderState.TestFunction.Less);
            RGIGraphicsPipeline finalProbe = depthPipeline(device, program, layout, state, format);
            for (boolean test : new boolean[]{true, false}) {
                state.setDepthTest(test);
                for (boolean write : new boolean[]{true, false}) {
                    state.setDepthWrite(write);
                    for (RenderState.TestFunction function : RenderState.TestFunction.values()) {
                        state.setDepthFunc(function);
                        RGIGraphicsPipeline comparison = depthPipeline(device, program, layout, state, format);
                        for (int i = 0; i < tests.length; i++) {
                            device.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
                            device.RGIBeginResourcePass(target, 0, 0, 0, 1);
                            RGICommandContext context = device.RGIGetCommandContext();
                            context.RGISetVertexInput(input);
                            context.RGISetGraphicsPipeline(initial);
                            context.RGISetShaderBindings(seed);
                            context.RGIDrawPrimitive(0, 6, 1);
                            context.RGISetGraphicsPipeline(comparison);
                            context.RGISetShaderBindings(tests[i]);
                            context.RGIDrawPrimitive(0, 6, 1);
                            // 只对右半部分再次测试，用来观察前一 draw 是否实际写入深度。
                            context.RGISetGraphicsPipeline(finalProbe);
                            context.RGISetShaderBindings(probe);
                            context.RGIDrawPrimitive(3, 3, 1);
                            device.RGIEndResourcePass();
                            device.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
                            device.RGISubmitResourceCommands();
                            ByteBuffer output = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
                            device.RGIReadRenderTargetResource(target, output);
                            byte[] pixels = new byte[output.remaining()];
                            output.get(pixels);
                            Files.write(root.resolve("depth-" + format + "-" + test + "-" + write + "-" + function + "-" + i + ".rgba"), pixels);
                        }
                        device.RGIDestroyResource(comparison);
                    }
                }
            }
            device.RGIDestroyResource(initial);
            device.RGIDestroyResource(finalProbe);
            device.RGIDestroyResource(target);
        }
    }

    private static RGIGraphicsPipeline depthPipeline(RGIInterface device, RGIShaderProgram program,
            RGIVertexLayout layout, RenderState state, Image.Format format) {
        return device.RGICreateGraphicsPipeline(new RGIGraphicsPipeline.Descriptor(program, layout, state,
                RGIGraphicsPipeline.Topology.TRIANGLES, 0, new Image.Format[]{Image.Format.RGBA8}, format, 1));
    }

    private static void stencil(RenderState state, StencilOperation operation, int route, int front, int back) {
        StencilOperation keep = StencilOperation.Keep;
        state.setStencil(true, route == 0 ? operation : keep, route == 1 ? operation : keep, route == 2 ? operation : keep,
                route == 0 ? operation : keep, route == 1 ? operation : keep, route == 2 ? operation : keep,
                route == 0 ? TestFunction.Never : TestFunction.Always, route == 0 ? TestFunction.Never : TestFunction.Always);
        state.setDepthFunc(route == 1 ? TestFunction.Never : TestFunction.Always);
        state.setFrontStencilReference(front);
        state.setBackStencilReference(back);
    }

    private static int result(StencilOperation operation, int stored, int reference) {
        switch (operation) {
            case Zero:
                return 0;
            case Replace:
                return reference;
            case Increment:
                return Math.min(255, stored + 1);
            case IncrementWrap:
                return (stored + 1) & 255;
            case Decrement:
                return Math.max(0, stored - 1);
            case DecrementWrap:
                return (stored - 1) & 255;
            case Invert:
                return stored ^ 255;
            default:
                return stored;
        }
    }

    private static void verifyStencil(RGIInterface device, RGIShaderProgram program, RGIVertexLayout layout,
            RGIVertexInput input, Path root) throws Exception {
        Image.Format format = Image.Format.Depth24Stencil8;
        RGIRenderTarget target = device.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(WIDTH, HEIGHT, format));
        RGIShaderBindings color = binding(device, program, ColorRGBA.Green);
        RenderState state = new RenderState();
        state.setFaceCullMode(RenderState.FaceCullMode.Off);
        state.setColorWrite(false);
        stencil(state, StencilOperation.Replace, 2, 0, 255);
        RGIGraphicsPipeline initial = depthPipeline(device, program, layout, state, format);
        for (StencilOperation operation : StencilOperation.values()) {
            for (int route = 0; route < 3; route++) {
                state.setColorWrite(false);
                stencil(state, operation, route, 5, 6);
                RGIGraphicsPipeline modify = depthPipeline(device, program, layout, state, format);
                stencil(state, StencilOperation.Keep, 2, result(operation, 0, 5), result(operation, 255, 6));
                state.setStencil(true, StencilOperation.Keep, StencilOperation.Keep, StencilOperation.Keep,
                        StencilOperation.Keep, StencilOperation.Keep, StencilOperation.Keep, TestFunction.Equal, TestFunction.Equal);
                state.setColorWrite(true);
                RGIGraphicsPipeline probe = depthPipeline(device, program, layout, state, format);
                device.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
                device.RGIBeginResourcePass(target, 0, 0, 0, 1);
                RGICommandContext context = device.RGIGetCommandContext();
                context.RGISetVertexInput(input);
                context.RGISetShaderBindings(color);
                for (RGIGraphicsPipeline pipeline : new RGIGraphicsPipeline[]{initial, modify, probe}) {
                    context.RGISetGraphicsPipeline(pipeline);
                    context.RGIDrawPrimitive(0, 6, 1);
                }
                device.RGIEndResourcePass();
                device.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
                device.RGISubmitResourceCommands();
                ByteBuffer output = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
                device.RGIReadRenderTargetResource(target, output);
                byte[] pixels = new byte[output.remaining()];
                output.get(pixels);
                for (int x : new int[]{WIDTH / 4, 3 * WIDTH / 4}) {
                    if (Byte.toUnsignedInt(pixels[((HEIGHT / 2) * WIDTH + x) * 4 + 1]) != 255) {
                        throw new AssertionError("Stencil operation failed " + operation + "/" + route + " x=" + x);
                    }
                }
                Files.write(root.resolve("stencil-" + operation + "-" + route + ".rgba"), pixels);
                device.RGIDestroyResource(modify);
                device.RGIDestroyResource(probe);
            }
        }
        device.RGIDestroyResource(initial);
        device.RGIDestroyResource(target);
    }

    private static byte[] render(RGIInterface device, RGIShaderProgram program, RGIVertexLayout layout,
            RenderState state, RGIRenderTarget target, RGIVertexInput input, RGIShaderBindings first,
            RGIShaderBindings second, Path root, String name) throws Exception {
        RGIGraphicsPipeline pipeline = device.RGICreateGraphicsPipeline(new RGIGraphicsPipeline.Descriptor(
                program, layout, state, RGIGraphicsPipeline.Topology.TRIANGLES, 0,
                new Image.Format[]{Image.Format.RGBA8}, null, 1));
        device.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
        device.RGIBeginResourcePass(target, .15f, .25f, .35f, .45f);
        RGICommandContext context = device.RGIGetCommandContext();
        context.RGISetGraphicsPipeline(pipeline);
        context.RGISetVertexInput(input);
        context.RGISetShaderBindings(first);
        context.RGIDrawPrimitive(0, 6, 1);
        context.RGISetShaderBindings(second);
        context.RGIDrawPrimitive(0, 6, 1);
        device.RGIEndResourcePass();
        device.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
        device.RGISubmitResourceCommands();
        ByteBuffer output = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
        device.RGIReadRenderTargetResource(target, output);
        byte[] pixels = new byte[output.remaining()];
        output.get(pixels);
        Files.write(root.resolve(name + ".rgba"), pixels);
        device.RGIDestroyResource(pipeline);
        return pixels;
    }
}
