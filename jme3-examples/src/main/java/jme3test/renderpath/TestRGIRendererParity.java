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
package jme3test.renderpath;

import com.jme3.app.SimpleApplication;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.filters.FXAAFilter;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import javax.imageio.ImageIO;

/**
 * Exercises the ordinary material/scene/FrameGraph API through the RGI backend.
 * Requires desktop OpenGL 4.3 with compute shaders and five color targets. No
 * external assets are required. Run {@code :jme3-examples:rgiRendererParitySmoke};
 * it exits after checking Forward, Deferred, CPU/GPU tiled deferred, resize and
 * restoration to Forward. Images are written to {@code build/rgi-parity}.
 * <p>
 * This is a correctness example, not a throughput benchmark. Framebuffer readback
 * is synchronous and occurs only at the end of each stage. For performance A/B,
 * use the same scene, resolution, presentation mode and driver, then separately
 * measure CPU submission, GPU execution and presentation; exclude capture frames.
 * It retains J3MD-owned shaders, material parameters, binary scene serialization,
 * GPU Scene, the existing render paths and a post-processing chain.
 * <pre>{@code
 * // 第一步：按原有方式启动 OpenGL 上下文，默认选择 RGI OpenGL 后端。
 * AppSettings settings = new AppSettings(true);
 * settings.setRenderer(AppSettings.LWJGL_OPENGL43);
 * settings.setGpuSceneEnabled(true);
 * // 第二步：材质仍以 j3md 声明 shader，不需要直接注册后端 shader ID。
 * Material material = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
 * material.setFloat("Metallic", 0f);
 * material.setFloat("Roughness", 0.6f);
 * // 第三步：在渲染线程沿用 RenderManager / FrameGraph 的管线切换。
 * renderManager.setRenderPath(RenderPath.TiledDeferredGPU);
 * // 第四步：恢复原来的 Forward 管线；资源仍由 Renderer 管理。
 * renderManager.setRenderPath(RenderPath.Forward);
 * }</pre>
 * Run the main method without arguments for an automatic visible demonstration,
 * or pass {@code --verify} for an offscreen check. No keyboard input is required.
 * Resources and captures are created, resized and released on the render thread.
 * Unsupported capabilities fail explicitly rather than skipping a requested path.
 */
public final class TestRGIRendererParity extends SimpleApplication {
    private static final RenderPath[] PATHS = {
        RenderPath.Forward, RenderPath.Deferred, RenderPath.TiledDeferredCPU,
        RenderPath.TiledDeferredGPU, RenderPath.Forward
    };
    private static final int STAGE_FRAMES = 90;
    private final Path output = Path.of(System.getProperty("rgi.parity.output", "build/rgi-parity"));
    private FrameBuffer target;
    private FilterPostProcessor post;
    private int frame;
    private byte[] firstForward;

    public static void main(String[] args) {
        TestRGIRendererParity app = new TestRGIRendererParity();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setResolution(640, 360);
        settings.setAudioRenderer(null);
        settings.setGammaCorrection(true);
        settings.setGpuSceneEnabled(true);
        settings.setVSync(false);
        settings.setFrameRate(-1);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(Arrays.asList(args).contains("--verify")
                ? JmeContext.Type.OffscreenSurface : JmeContext.Type.Display);
    }

    @Override
    public void simpleInitApp() {
        getSceneServices().setEnabled(false);
        setDisplayFps(false);
        setDisplayStatView(false);
        flyCam.setEnabled(false);
        if (!(renderer instanceof RGIRenderer)) {
            throw new AssertionError("Expected the RGI renderer facade");
        }
        System.out.println("RGI_BACKEND " + ((RGIRenderer) renderer).getRGI().getClass().getName());
        cam.setLocation(new Vector3f(7, 5, 9));
        cam.lookAt(new Vector3f(0, 0, 0), Vector3f.UNIT_Y);
        cam.setFrustumPerspective(45, 640f / 360f, 0.1f, 80);
        viewPort.setBackgroundColor(new ColorRGBA(.025f, .04f, .07f, 1));
        Node objects = new Node("serialized PBR scene");
        Material stone = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
        stone.setColor("BaseColor", ColorRGBA.White);
        stone.setFloat("Metallic", 0f);
        stone.setFloat("Roughness", .6f);
        stone.setTexture("BaseColorMap", createChecker());
        Geometry floor = new Geometry("floor", new Box(4, .15f, 4));
        floor.setLocalTranslation(0, -1.2f, 0);
        floor.setMaterial(stone);
        objects.attachChild(floor);
        for (int i = 0; i < 9; i++) {
            Geometry sphere = new Geometry("sphere-" + i, new Sphere(16, 24, .55f));
            sphere.setLocalTranslation((i % 3 - 1) * 1.5f, 0, (i / 3 - 1) * 1.5f);
            Material material = stone.clone();
            material.setFloat("Metallic", (i % 3) * .4f);
            material.setFloat("Roughness", .2f + (i / 3) * .35f);
            sphere.setMaterial(material);
            objects.attachChild(sphere);
        }
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            BinaryExporter.getInstance().save(objects, bytes);
            BinaryImporter importer = BinaryImporter.getInstance();
            importer.setAssetManager(assetManager);
            rootNode.attachChild((Node) importer.load(new ByteArrayInputStream(bytes.toByteArray())));
            Files.createDirectories(output);
        } catch (Exception exception) {
            throw new IllegalStateException("Scene round-trip failed", exception);
        }
        DirectionalLight key = new DirectionalLight(new Vector3f(-1, -2, -1).normalizeLocal(), ColorRGBA.White);
        rootNode.addLight(key);
        DirectionalLight fill = new DirectionalLight(new Vector3f(1, -.3f, 1).normalizeLocal(), new ColorRGBA(.2f, .25f, .35f, 1));
        rootNode.addLight(fill);
        post = new FilterPostProcessor(assetManager);
        post.addFilter(new FXAAFilter());
        viewPort.addProcessor(post);
        resizeTarget(640, 360);
        renderManager.setRenderPath(PATHS[0]);
    }

    private Texture2D createChecker() {
        ByteBuffer data = BufferUtils.createByteBuffer(8 * 8 * 4);
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                boolean bright = ((x / 2 + y / 2) & 1) == 0;
                data.put((byte) (bright ? 210 : 60));
                data.put((byte) (bright ? 150 : 85));
                data.put((byte) (bright ? 75 : 140));
                data.put((byte) 255);
            }
        }
        data.flip();
        Texture2D texture = new Texture2D(new Image(Image.Format.RGBA8, 8, 8, data, ColorSpace.sRGB));
        texture.setMinFilter(Texture.MinFilter.Trilinear);
        texture.setMagFilter(Texture.MagFilter.Nearest);
        texture.setWrap(Texture.WrapMode.Repeat);
        return texture;
    }

    private void resizeTarget(int width, int height) {
        FrameBuffer previous = target;
        target = new FrameBuffer(width, height, 1);
        target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        viewPort.setOutputFrameBuffer(target);
        if (post.isInitialized()) {
            post.setFinalOutputFrameBuffer(target);
            post.reshape(viewPort, width, height);
        }
        cam.resize(width, height, true);
        if (previous != null) {
            renderer.deleteFrameBuffer(previous);
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        int stage = frame / STAGE_FRAMES;
        if (frame % STAGE_FRAMES == 0 && stage < PATHS.length) {
            if (stage == 2) {
                resizeTarget(512, 288);
            } else if (stage == 3) {
                resizeTarget(640, 360);
            }
            renderManager.setRenderPath(PATHS[stage]);
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        frame++;
        if (frame % STAGE_FRAMES != 0) {
            return;
        }
        int stage = frame / STAGE_FRAMES - 1;
        ByteBuffer buffer = BufferUtils.createByteBuffer(cam.getWidth() * cam.getHeight() * 4);
        renderer.readFrameBufferWithFormat(target, buffer, Image.Format.RGBA8);
        byte[] bytes = new byte[buffer.capacity()];
        buffer.clear();
        buffer.get(bytes);
        if (stage == 0) {
            firstForward = bytes;
        } else if (stage == PATHS.length - 1 && !Arrays.equals(firstForward, bytes)) {
            throw new AssertionError("Forward image changed after path switching and resize");
        }
        saveImage(stage, bytes);
        System.out.println("RGI_STAGE_PASS " + PATHS[stage] + " " + cam.getWidth() + "x" + cam.getHeight());
        if (stage == PATHS.length - 1) {
            viewPort.setOutputFrameBuffer(null);
            renderer.deleteFrameBuffer(target);
            target = null;
            System.out.println("RGI_RENDERER_PARITY_PASS");
            stop();
        }
    }

    private void saveImage(int stage, byte[] bytes) {
        int width = cam.getWidth();
        int height = cam.getHeight();
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int min = 255;
        int max = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int index = ((height - 1 - y) * width + x) * 4;
                int red = bytes[index] & 255;
                int green = bytes[index + 1] & 255;
                int blue = bytes[index + 2] & 255;
                min = Math.min(min, Math.min(red, Math.min(green, blue)));
                max = Math.max(max, Math.max(red, Math.max(green, blue)));
                image.setRGB(x, y, (red << 16) | (green << 8) | blue);
            }
        }
        if (max - min < 20) {
            throw new AssertionError("Framebuffer lacks visible scene content");
        }
        try {
            ImageIO.write(image, "png", output.resolve(stage + "-" + PATHS[stage] + ".png").toFile());
        } catch (Exception exception) {
            throw new IllegalStateException("Cannot write capture", exception);
        }
    }

    @Override
    public void handleError(String message, Throwable error) {
        System.err.println(message);
        if (error != null) {
            error.printStackTrace();
        }
        System.exit(1);
    }
}
