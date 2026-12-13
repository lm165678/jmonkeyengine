/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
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
package com.jme3.renderer.opengl;

import com.jme3.app.SimpleApplication;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.system.Timer;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Application-context test of direct and actual RGI Bypass=false offscreen
 * execution. Requires desktop GL4.3 and a complete external scene asset root.
 * Configure rgi.app.assets, model, path, output and bypass (default true).
 * Both runs use640x360, fixed1/60 steps,96 frames and capture48..95. There are
 * no input controls. Compare corresponding raw RGBA files byte for byte, and
 * require a normal native process exit after the destroy-thread marker.
 * The recorded run also reports observed GPU-completed full frames from the
 * context counter. Reading that counter does not synchronize either thread;
 * the existing pixel readbacks do. Prefix readbacks are not completed frames.
 * This is a pixel/lifecycle diagnostic, not a performance benchmark.
 *
 * <pre>{@code
 * // 第一步：准备完整资产，使用 direct 模式保存参考图。
 * // java -Drgi.app.assets=E:/MyWorks/JmonkeyProjects/TestGame/assets
 * //      -Drgi.app.output=build/rgi-app-direct -Drgi.app.bypass=true
 * //      <classpath options> com.jme3.renderer.opengl.TestRGIApplicationThreads
 * // 第二步：相同资产/尺寸/路径，改 bypass=false 和独立 output 后再运行。
 * // 第三步：比较 frame-48.rgba 到 frame-95.rgba，任何差异都不通过。
 * // 第四步：检查 init/update/destroy 在预期应用线程，且进程正常退出。
 * }</pre>
 */
public final class TestRGIApplicationThreads extends SimpleApplication {
    private final boolean bypass = Boolean.parseBoolean(System.getProperty("rgi.app.bypass", "true"));
    private final Path output = Path.of(System.getProperty("rgi.app.output", "build/rgi-application-threads"));
    private int frame;

    public static void main(String[] args) {
        TestRGIApplicationThreads app = new TestRGIApplicationThreads();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setRgiBypass(app.bypass);
        settings.setResolution(640, 360);
        settings.setAudioRenderer(null);
        settings.setSamples(0);
        settings.setVSync(false);
        settings.setFrameRate(-1);
        settings.setGammaCorrection(true);
        settings.setGraphicsDebug(true);
        settings.setGpuSceneEnabled(true);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setLostFocusBehavior(com.jme3.app.LostFocusBehavior.Disabled);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        try {
            String assets = System.getProperty("rgi.app.assets");
            if (assets == null || !Files.isDirectory(Path.of(assets))) {
                throw new IllegalArgumentException("Set rgi.app.assets to a complete scene asset directory");
            }
            Files.createDirectories(output);
            assetManager.registerLocator(assets, FileLocator.class);
            rootNode.attachChild(assetManager.loadModel(System.getProperty("rgi.app.model", "Scenes/TestScene6.j3o")));
            renderManager.setRenderPath(RenderPath.valueOf(System.getProperty("rgi.app.path", "Forward")));
            setDisplayFps(false);
            setDisplayStatView(false);
            if (flyCam != null) {
                flyCam.setEnabled(false);
            }
            setTimer(new FixedTimer());
            if (!bypass && ((RGIRenderer) renderer).getRGI() instanceof OpenGLDrv) {
                throw new AssertionError("Bypass=false application received the direct device facade");
            }
            System.out.println("RGI_APP_INIT bypass=" + bypass + " thread=" + Thread.currentThread().getName());
        } catch (Exception failure) {
            handleError("Application-thread diagnostic initialization failed", failure);
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (frame >= 48) {
            ByteBuffer data = BufferUtils.createByteBuffer(cam.getWidth() * cam.getHeight() * 4);
            try {
                renderer.readFrameBufferWithFormat(null, data, Image.Format.RGBA8);
                byte[] bytes = new byte[data.capacity()];
                data.clear();
                data.get(bytes);
                boolean varied = false;
                for (int offset = 4; offset < bytes.length; offset += 4) {
                    if (bytes[offset] != bytes[0] || bytes[offset + 1] != bytes[1] || bytes[offset + 2] != bytes[2]) {
                        varied = true;
                        break;
                    }
                }
                if (!varied) {
                    throw new AssertionError("Application diagnostic captured a blank frame");
                }
                Files.write(output.resolve("frame-" + frame + ".rgba"), bytes);
            } catch (Exception failure) {
                handleError("Application-thread capture failed", failure);
            } finally {
                BufferUtils.destroyDirectBuffer(data);
            }
        }
        frame++;
        if (frame == 96) {
            stop();
        }
    }

    @Override
    public void destroy() {
        super.destroy();
        if (!bypass) {
            try {
                // 第一步：在应用线程读取已发布计数，不调用 GL、不增加同步。
                long completed = (Long) context.getClass().getMethod("getRgiCompletedFrameCount").invoke(context);
                // 第二步：确认设备确实完成过完整帧；此像素夹具不用于计算 FPS。
                if (completed <= 0) {
                    throw new AssertionError("No observed GPU-completed application frames");
                }
                System.out.println("RGI_APP_GPU_COMPLETED frames=" + completed);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Missing two-thread completion counter", failure);
            }
        }
        System.out.println("RGI_APP_DESTROY bypass=" + bypass + " frames=" + frame
                + " thread=" + Thread.currentThread().getName());
    }

    @Override
    public void handleError(String message, Throwable failure) {
        System.err.println(message);
        if (failure != null) {
            failure.printStackTrace();
        }
        System.exit(2);
    }

    private static final class FixedTimer extends Timer {
        private long ticks;
        public long getTime() {
            return ticks;
        }
        public long getResolution() {
            return 60;
        }
        public float getFrameRate() {
            return 60;
        }
        public float getTimePerFrame() {
            return 1f / 60f;
        }
        public void update() {
            ticks++;
        }
        public void reset() {
            ticks = 0;
        }
    }
}
